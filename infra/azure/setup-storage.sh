#!/usr/bin/env bash
# Issue #80: Azure Blob Storage for media (staging). Idempotent: safe to run again; it only creates what is missing and re-applies
# the settings. Needs the Azure CLI, logged in (az login) on the right subscription (az account set --subscription <id>).
#
#   ./infra/azure/setup-storage.sh                 # defaults below
#   STORAGE_ACCOUNT=stfreshvendstg2 ./infra/azure/setup-storage.sh   # if the name is taken (globally unique, 3-24 lowercase/digits)
#
# The script never prints the account key or the connection string. Read it yourself, straight into the server's .env:
#   az storage account show-connection-string -g rg-freshvend-staging -n stfreshvendstg --query connectionString -o tsv
set -euo pipefail

RESOURCE_GROUP="${RESOURCE_GROUP:-rg-freshvend-staging}"
STORAGE_ACCOUNT="${STORAGE_ACCOUNT:-stfreshvendstg}"
LOCATION="${LOCATION:-southeastasia}"
CATALOG_CONTAINER="${CATALOG_CONTAINER:-catalog}"
PRIVATE_CONTAINER="${PRIVATE_CONTAINER:-private}"
SOFT_DELETE_DAYS="${SOFT_DELETE_DAYS:-7}"
COOL_AFTER_DAYS="${COOL_AFTER_DAYS:-180}"

command -v az >/dev/null || { echo "Azure CLI (az) is required: https://learn.microsoft.com/cli/azure/install-azure-cli" >&2; exit 1; }
az account show --query "{subscription:name, id:id}" -o tsv >/dev/null || { echo "Run az login first" >&2; exit 1; }
echo "Subscription: $(az account show --query name -o tsv)"

if ! [[ "$STORAGE_ACCOUNT" =~ ^[a-z0-9]{3,24}$ ]]; then
  echo "STORAGE_ACCOUNT must be 3-24 lowercase letters or digits" >&2
  exit 1
fi

echo "1/6 Resource group $RESOURCE_GROUP ($LOCATION)"
az group create --name "$RESOURCE_GROUP" --location "$LOCATION" --output none

echo "2/6 Storage account $STORAGE_ACCOUNT"
if az storage account show --resource-group "$RESOURCE_GROUP" --name "$STORAGE_ACCOUNT" --output none 2>/dev/null; then
  echo "    exists, re-applying the security settings"
else
  available=$(az storage account check-name --name "$STORAGE_ACCOUNT" --query nameAvailable -o tsv)
  if [[ "$available" != "true" ]]; then
    echo "The name $STORAGE_ACCOUNT is taken by another Azure customer; rerun with STORAGE_ACCOUNT=<other name>" >&2
    exit 1
  fi
  az storage account create --resource-group "$RESOURCE_GROUP" --name "$STORAGE_ACCOUNT" --location "$LOCATION" \
    --kind StorageV2 --sku Standard_LRS --access-tier Hot \
    --https-only true --min-tls-version TLS1_2 --allow-blob-public-access true --allow-shared-key-access true \
    --output none
fi
# Public blob access is needed by the catalog container only; shared key = the connection string used by the backend.
az storage account update --resource-group "$RESOURCE_GROUP" --name "$STORAGE_ACCOUNT" \
  --https-only true --min-tls-version TLS1_2 --allow-blob-public-access true --allow-shared-key-access true --output none

# Management-plane calls below (az storage container-rm, blob-service-properties) need no account key.
echo "3/6 Container $CATALOG_CONTAINER (anonymous read of a known blob name, no listing)"
if az storage container-rm show --resource-group "$RESOURCE_GROUP" --storage-account "$STORAGE_ACCOUNT" --name "$CATALOG_CONTAINER" --output none 2>/dev/null; then
  az storage container-rm update --resource-group "$RESOURCE_GROUP" --storage-account "$STORAGE_ACCOUNT" --name "$CATALOG_CONTAINER" \
    --public-access blob --output none
else
  az storage container-rm create --resource-group "$RESOURCE_GROUP" --storage-account "$STORAGE_ACCOUNT" --name "$CATALOG_CONTAINER" \
    --public-access blob --output none
fi

echo "4/6 Container $PRIVATE_CONTAINER (no anonymous access)"
if az storage container-rm show --resource-group "$RESOURCE_GROUP" --storage-account "$STORAGE_ACCOUNT" --name "$PRIVATE_CONTAINER" --output none 2>/dev/null; then
  az storage container-rm update --resource-group "$RESOURCE_GROUP" --storage-account "$STORAGE_ACCOUNT" --name "$PRIVATE_CONTAINER" \
    --public-access off --output none
else
  az storage container-rm create --resource-group "$RESOURCE_GROUP" --storage-account "$STORAGE_ACCOUNT" --name "$PRIVATE_CONTAINER" \
    --public-access off --output none
fi

echo "5/6 Blob soft delete ($SOFT_DELETE_DAYS days), no CORS (uploads go through the backend)"
az storage account blob-service-properties update --resource-group "$RESOURCE_GROUP" --account-name "$STORAGE_ACCOUNT" \
  --enable-delete-retention true --delete-retention-days "$SOFT_DELETE_DAYS" --output none
# CORS rules are left empty on purpose: no browser uploads directly, and the web shows every image (private ones too) through the
# signed URLs in the API JSON with <img src>, which needs no CORS. A browser fetch() that follows a 302 to blob storage would.

echo "6/6 Lifecycle rule: $PRIVATE_CONTAINER/work-orders/* older than $COOL_AFTER_DAYS days -> Cool"
policy_file="$(mktemp)"
trap 'rm -f "$policy_file"' EXIT
cat > "$policy_file" <<JSON
{
  "rules": [
    {
      "enabled": true,
      "name": "work-order-evidence-to-cool",
      "type": "Lifecycle",
      "definition": {
        "filters": { "blobTypes": ["blockBlob"], "prefixMatch": ["${PRIVATE_CONTAINER}/work-orders/"] },
        "actions": { "baseBlob": { "tierToCool": { "daysAfterModificationGreaterThan": ${COOL_AFTER_DAYS} } } }
      }
    }
  ]
}
JSON
az storage account management-policy create --resource-group "$RESOURCE_GROUP" --account-name "$STORAGE_ACCOUNT" \
  --policy @"$policy_file" --output none

echo
echo "Done. Summary (no secrets):"
az storage account show --resource-group "$RESOURCE_GROUP" --name "$STORAGE_ACCOUNT" \
  --query "{name:name, location:location, kind:kind, sku:sku.name, httpsOnly:enableHttpsTrafficOnly, minTls:minimumTlsVersion, publicBlobAccess:allowBlobPublicAccess, blobEndpoint:primaryEndpoints.blob}" \
  --output table
az storage container-rm list --resource-group "$RESOURCE_GROUP" --storage-account "$STORAGE_ACCOUNT" \
  --query "[].{container:name, publicAccess:publicAccess}" --output table
az storage account blob-service-properties show --resource-group "$RESOURCE_GROUP" --account-name "$STORAGE_ACCOUNT" \
  --query "{softDelete:deleteRetentionPolicy.enabled, days:deleteRetentionPolicy.days}" --output table
echo
echo "Next, on the server, into the ignored .env (never commit or paste it anywhere):"
echo "  AZURE_STORAGE_CONNECTION_STRING=<az storage account show-connection-string -g $RESOURCE_GROUP -n $STORAGE_ACCOUNT --query connectionString -o tsv>"
echo "  MEDIA_PUBLIC_BASE_URL=https://${STORAGE_ACCOUNT}.blob.core.windows.net/${CATALOG_CONTAINER}"
