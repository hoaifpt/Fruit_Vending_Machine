// BE #164 (PLAN-1): maintenance plan create / PATCH carry the checklist and column task templates (null or absent =
// unchanged, [] = clear). The mock modules that own those templates plug their replace functions in here; this module
// imports nothing at run time, so the work order modules can share it without an import cycle.
import type { HandlerContext } from './handlers.ts'
import type { MockPlan } from './work-orders.ts'

export const planTemplates: {
  checklist?: (ctx: HandlerContext, plan: MockPlan, items: unknown) => void
  tasks?: (ctx: HandlerContext, plan: MockPlan, tasks: unknown) => void
} = {}
