import { apiRequest, type PageResult } from '@/api/client';

export type WorkOrderType = 'RESTOCK' | 'MAINTENANCE' | 'INCIDENT';
export type WorkOrderStatus =
  | 'OPEN'
  | 'ASSIGNED'
  | 'IN_PROGRESS'
  | 'PENDING_REVIEW'
  | 'DONE'
  | 'REJECTED'
  | 'CANCELLED'
  | string;

export interface WorkOrder {
  id: string;
  code: string;
  type: WorkOrderType;
  status: WorkOrderStatus;
  priority: 'LOW' | 'NORMAL' | 'HIGH' | 'URGENT' | string;
  source?: string;
  machineId: string;
  machineCode?: string;
  machineName?: string;
  assigneeId?: string | null;
  assigneeEmail?: string | null;
  assigneeName?: string | null;
  title: string;
  description?: string | null;
  resultNote?: string | null;
  rejectionReason?: string | null;
  dueAt?: string | null;
  startedAt?: string | null;
  completedAt?: string | null;
  version: number;
  createdAt: string;
}

export interface ChecklistItem {
  id: string;
  label: string;
  required: boolean;
  checked: boolean;
  note?: string | null;
}

export interface WorkOrderAttachment {
  id: string;
  phase: 'AT_MACHINE' | 'BEFORE' | 'AFTER' | 'CHECKLIST';
  checklistItemId?: string | null;
  caption?: string | null;
  url: string;
  thumbnailUrl?: string | null;
  createdAt: string;
}

export interface RestockLine {
  id: string;
  slotId: string;
  slotCode: string;
  productId: string;
  productName: string;
  plannedQuantity: number;
  loadedQuantity: number;
}

export interface MaintenanceCommand {
  id: string;
  commandCode?: string;
  machineId: string;
  slotId?: string | null;
  slotCode?: string | null;
  operation: 'REMOVE_ITEM' | 'EMPTY_COLUMN' | 'OPEN_REFILL' | 'CLOSE_REFILL' | 'CLOSE_COLUMN' | 'RESET' | string;
  status: 'PENDING' | 'SENT' | 'ACCEPTED' | 'COMPLETED' | 'FAILED' | 'NEEDS_RECONCILIATION' | 'RECONCILED' | string;
  reason?: string | null;
  note?: string | null;
  parentCommandId?: string | null;
  bowlCount?: number | null;
  bowlCountMismatch?: boolean | null;
  createdAt: string;
}

export const workOrdersApi = {
  listAll: (params: { status?: string; type?: string; machineId?: string; page?: number; size?: number } = {}) =>
    apiRequest<PageResult<WorkOrder>>('/work-orders', { query: params }),

  listMine: (params: { status?: string; page?: number; size?: number } = {}) =>
    apiRequest<PageResult<WorkOrder>>('/work-orders/me', { query: params }),

  getById: (id: string) => apiRequest<WorkOrder>(`/work-orders/${id}`),

  create: (body: {
    type: WorkOrderType;
    machineId: string;
    title: string;
    description?: string;
    priority: string;
    assigneeId?: string | null;
    dueAt?: string | null;
  }) => apiRequest<WorkOrder>('/work-orders', { method: 'POST', body }),

  assign: (id: string, assigneeId: string) =>
    apiRequest<WorkOrder>(`/work-orders/${id}/assign`, { method: 'POST', body: { assigneeId } }),

  unassign: (id: string) => apiRequest<WorkOrder>(`/work-orders/${id}/unassign`, { method: 'POST' }),

  start: (id: string) => apiRequest<WorkOrder>(`/work-orders/${id}/start`, { method: 'POST' }),

  addNote: (id: string, note: string) =>
    apiRequest<void>(`/work-orders/${id}/notes`, { method: 'POST', body: { note } }),

  complete: (
    id: string,
    body: {
      resultNote: string;
      resolveLinkedAlerts?: boolean;
      lineVariances?: Array<{ lineId: string; reason: string }>;
    },
  ) => apiRequest<WorkOrder>(`/work-orders/${id}/complete`, { method: 'POST', body }),

  cancel: (id: string, reason: string) =>
    apiRequest<WorkOrder>(`/work-orders/${id}/cancel`, { method: 'POST', body: { reason } }),

  listAttachments: (id: string) => apiRequest<WorkOrderAttachment[]>(`/work-orders/${id}/attachments`),

  uploadAttachment: (
    id: string,
    file: File,
    phase: 'AT_MACHINE' | 'BEFORE' | 'AFTER' | 'CHECKLIST',
    checklistItemId?: string,
    caption?: string,
  ) => {
    const formData = new FormData();
    formData.append('file', file);
    formData.append('phase', phase);
    if (checklistItemId) formData.append('checklistItemId', checklistItemId);
    if (caption) formData.append('caption', caption);
    return apiRequest<WorkOrderAttachment>(`/work-orders/${id}/attachments`, {
      method: 'POST',
      body: formData,
    });
  },

  deleteAttachment: (id: string, attachmentId: string) =>
    apiRequest<void>(`/work-orders/${id}/attachments/${attachmentId}`, { method: 'DELETE' }),

  checkItem: (id: string, itemId: string, checked: boolean, note?: string) =>
    apiRequest<ChecklistItem>(`/work-orders/${id}/checklist/${itemId}/check`, {
      method: 'POST',
      body: { checked, note: note ?? null },
    }),

  getReview: (id: string) =>
    apiRequest<{
      workOrder: WorkOrder;
      attachments: WorkOrderAttachment[];
      checklist: ChecklistItem[];
      restockLines?: RestockLine[];
    }>(`/work-orders/${id}/review`),

  approve: (id: string, version: number, note?: string) =>
    apiRequest<WorkOrder>(`/work-orders/${id}/approve`, {
      method: 'POST',
      body: { version, note: note || null },
    }),

  reject: (id: string, version: number, reason: string) =>
    apiRequest<WorkOrder>(`/work-orders/${id}/reject`, {
      method: 'POST',
      body: { version, reason },
    }),

  getRestockView: (id: string) =>
    apiRequest<{ lines: RestockLine[] }>(`/work-orders/${id}/restock`),

  loadRestockLine: (
    workOrderId: string,
    lineId: string,
    body: { batchId: string; quantity: number; acknowledgeExpiryInversion: boolean },
  ) =>
    apiRequest<void>(`/work-orders/${workOrderId}/restock-lines/${lineId}/loads`, {
      method: 'POST',
      body,
    }),

  sendSlotCommand: (
    machineId: string,
    slotId: string,
    idempotencyKey: string,
    body: {
      operation: 'REMOVE_ITEM' | 'EMPTY_COLUMN' | 'OPEN_REFILL' | 'CLOSE_REFILL' | 'CLOSE_COLUMN';
      reason?: string | null;
      note?: string | null;
      inventoryItemId?: string | null;
      workOrderId: string;
    },
  ) =>
    apiRequest<MaintenanceCommand>(`/machines/${machineId}/slots/${slotId}/maintenance-commands`, {
      method: 'POST',
      idempotencyKey,
      body,
    }),

  getCommand: (commandId: string) => apiRequest<MaintenanceCommand>(`/maintenance-commands/${commandId}`),

  reconcileCommand: (commandId: string, outcome: 'DONE' | 'NOT_DONE', note: string) =>
    apiRequest<MaintenanceCommand>(`/maintenance-commands/${commandId}/reconcile`, {
      method: 'POST',
      body: { outcome, note },
    }),

  removeInventoryManually: (itemId: string, workOrderId: string, reason: string) =>
    apiRequest<void>(`/inventory/${itemId}/remove`, {
      method: 'POST',
      body: { workOrderId, reason },
    }),
};
