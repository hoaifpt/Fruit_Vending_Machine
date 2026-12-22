// Draft of the backend change asked in the BE spec (dac-ta-luong-staff-va-api.md, section 9e): a maintenance plan repeats
// once a day, a week, a month or a year (`repeatUnit`). Months and years follow the calendar (same day next month / year,
// the last day of a shorter month), not 30 / 365 days. `intervalDays` stays for older plans and older servers.
// Replace with the generated schemas once api-contract/api.yaml has it.
import type { components } from '../schema'

export type RepeatUnit = 'DAILY' | 'WEEKLY' | 'MONTHLY' | 'YEARLY'
type WithRepeat = { repeatUnit?: RepeatUnit | null }

export type MaintenancePlanV = components['schemas']['MaintenancePlanResponse'] & WithRepeat
export type CreateMaintenancePlanRequestV = components['schemas']['CreateMaintenancePlanRequest'] & WithRepeat
export type UpdateMaintenancePlanRequestV = components['schemas']['UpdateMaintenancePlanRequest'] & WithRepeat
