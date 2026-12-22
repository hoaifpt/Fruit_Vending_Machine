// Draft of the backend change asked in the BE spec (dac-ta-luong-staff-va-api.md, section 9b): POST /products and
// POST /product-batches no longer need their code (`sku`, `batchCode`). The web sends none; the backend generates a
// unique one and returns it in the 201 response. Replace with the generated schemas once api-contract/api.yaml has it.
import type { components } from '../schema'

/** POST /products body: `sku` optional (the web sends none). */
export type CreateProductRequestV = Omit<components['schemas']['CreateProductRequest'], 'sku'> & { sku?: string }

/** POST /product-batches body: `batchCode` optional (the web sends none). */
export type CreateProductBatchRequestV = Omit<components['schemas']['CreateProductBatchRequest'], 'batchCode'> & { batchCode?: string }
