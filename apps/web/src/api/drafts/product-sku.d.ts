// Draft of the backend change asked in the BE spec (dac-ta-luong-staff-va-api.md, section 9b): POST /products no longer
// needs `sku`; left out, the backend generates a unique one and returns it in the 201 response. Replace with the
// generated schema once api-contract/api.yaml has it.
import type { components } from '../schema'

/** POST /products body: `sku` optional (the web sends none; the backend generates it). */
export type CreateProductRequestV = Omit<components['schemas']['CreateProductRequest'], 'sku'> & { sku?: string }
