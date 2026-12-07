export interface FieldErrorItem {
  field: string;
  message: string;
}

export interface ApiErrorEnvelope {
  timestamp?: string;
  status?: number;
  error?: string;
  message?: string;
  path?: string;
  fieldErrors?: Record<string, string> | FieldErrorItem[];
}

export type BusinessErrorCode =
  | 'MACHINE_COMMAND_IN_PROGRESS'
  | 'MACHINE_NOT_IN_MAINTENANCE'
  | 'MACHINE_OFFLINE'
  | 'COLUMN_OPEN'
  | 'SLOT_HAS_RESERVED_ITEM'
  | 'SLOT_EMPTY'
  | 'NOT_HEAD_ITEM'
  | 'HEAD_NOT_REMOVABLE'
  | 'REFILL_GATE_OPEN'
  | 'IDEMPOTENCY_KEY_REUSED'
  | 'NOT_RECONCILABLE'
  | 'EFFECT_NOT_POSSIBLE'
  | 'KIOSK_ORDER_IN_PROGRESS'
  | 'EVIDENCE_INCOMPLETE'
  | 'EXPIRY_INVERSION'
  | 'RESTOCK_WITHOUT_LINES'
  | 'LINE_ALREADY_LOADED'
  | 'DUPLICATE_LINE'
  | 'SLOT_INACTIVE'
  | 'PRODUCT_INACTIVE'
  | 'NOTHING_TO_RESTOCK'
  | 'WORK_ORDER_NOT_IN_PROGRESS'
  | 'BATCH_PRODUCT_MISMATCH'
  | 'BATCH_EXPIRED'
  | 'SLOT_CAPACITY_EXCEEDED'
  | 'BATCH_QUANTITY_EXCEEDED'
  | 'RESTOCK_VARIANCE_REASON_REQUIRED';

const BUSINESS_CODE_MESSAGES: Partial<Record<BusinessErrorCode, string>> = {
  MACHINE_COMMAND_IN_PROGRESS: 'Máy đang thực hiện một lệnh khác, vui lòng đợi hoàn tất.',
  MACHINE_NOT_IN_MAINTENANCE: 'Máy chưa ở trạng thái Bảo trì (MAINTENANCE).',
  MACHINE_OFFLINE: 'Máy đang ngoại tuyến (OFFLINE), không thể gửi lệnh.',
  COLUMN_OPEN: 'Ngăn đang mở xả cột. Vui lòng hoàn thành xả tô trước khi thao tác tiếp.',
  SLOT_HAS_RESERVED_ITEM: 'Ngăn đang có hộp được giữ cho đơn hàng, không thể thao tác.',
  SLOT_EMPTY: 'Ngăn hiện đang trống.',
  REFILL_GATE_OPEN: 'Cổng nạp đang mở. Vui lòng đóng cổng nạp trước khi tiếp tục.',
  KIOSK_ORDER_IN_PROGRESS: 'Máy đang có một đơn hàng chưa hoàn tất.',
  EVIDENCE_INCOMPLETE: 'Minh chứng chưa đủ theo yêu cầu của loại phiếu.',
  EXPIRY_INVERSION: 'Lô hàng mới hết hạn sớm hơn các hộp đang nằm dưới trong ngăn.',
  RESTOCK_VARIANCE_REASON_REQUIRED: 'Vui lòng nhập lý do chênh lệch số lượng nạp hàng.',
};

export function extractBusinessCode(message: string | undefined): BusinessErrorCode | null {
  if (!message) return null;
  const match = /^([A-Z][A-Z0-9_]+)(?::|\s|$)/.exec(message.trim());
  if (!match) return null;
  return match[1] as BusinessErrorCode;
}

export function normalizeFieldErrors(
  fieldErrors?: Record<string, string> | FieldErrorItem[],
): Record<string, string> {
  if (!fieldErrors) return {};
  if (Array.isArray(fieldErrors)) {
    return fieldErrors.reduce<Record<string, string>>((acc, item) => {
      if (item?.field && item?.message) {
        acc[item.field] = item.message;
      }
      return acc;
    }, {});
  }
  return fieldErrors;
}

export class ApiError extends Error {
  readonly status: number;
  readonly businessCode: BusinessErrorCode | null;
  readonly fieldErrors: Record<string, string>;
  readonly retryAfterSeconds: number | null;
  readonly rawBody: unknown;
  readonly isNetworkError: boolean;

  constructor(params: {
    status: number;
    message: string;
    businessCode?: BusinessErrorCode | null;
    fieldErrors?: Record<string, string>;
    retryAfterSeconds?: number | null;
    rawBody?: unknown;
    isNetworkError?: boolean;
  }) {
    super(params.message);
    this.name = 'ApiError';
    this.status = params.status;
    this.businessCode = params.businessCode ?? null;
    this.fieldErrors = params.fieldErrors ?? {};
    this.retryAfterSeconds = params.retryAfterSeconds ?? null;
    this.rawBody = params.rawBody;
    this.isNetworkError = Boolean(params.isNetworkError);
  }
}

/**
 * Map API errors into safe Vietnamese user-facing messages.
 * Only 400 and 409 surface backend business `message`; Kiosk never shows raw backend text.
 */
export function getUserErrorMessage(
  error: unknown,
  options: { isKiosk?: boolean; fallback?: string } = {},
): string {
  const { isKiosk = false, fallback = 'Đã có lỗi xảy ra. Vui lòng thử lại.' } = options;

  if (error instanceof ApiError) {
    if (error.isNetworkError) {
      return isKiosk
        ? 'Kết nối tạm thời gián đoạn. Vui lòng thử lại.'
        : 'Không thể kết nối đến máy chủ. Vui lòng kiểm tra mạng.';
    }
    if (error.status === 401) {
      return isKiosk ? 'Thiết bị chưa được kết nối hợp lệ.' : 'Phiên đăng nhập đã hết hạn.';
    }
    if (error.status === 403) {
      return 'Bạn không có quyền thực hiện thao tác này.';
    }
    if (error.status === 413) {
      return 'Tệp tải lên vượt quá dung lượng cho phép.';
    }
    if (error.status === 429) {
      const wait = error.retryAfterSeconds ?? 5;
      return `Thao tác quá nhanh, thử lại sau ${wait} giây.`;
    }
    if (error.status === 502 && isKiosk) {
      return 'Cổng thanh toán đang bận, vui lòng thử lại.';
    }
    if (error.status >= 500) {
      return isKiosk
        ? 'Hệ thống đang bận, vui lòng thử lại sau.'
        : 'Máy chủ đang gặp sự cố. Vui lòng thử lại sau.';
    }
    if (isKiosk) {
      if (error.businessCode && BUSINESS_CODE_MESSAGES[error.businessCode]) {
        return BUSINESS_CODE_MESSAGES[error.businessCode]!;
      }
      return fallback;
    }
    if (error.status === 400 || error.status === 409) {
      if (error.businessCode && BUSINESS_CODE_MESSAGES[error.businessCode]) {
        return `${BUSINESS_CODE_MESSAGES[error.businessCode]} (${error.message})`;
      }
      return error.message || fallback;
    }
    return error.message || fallback;
  }

  if (error instanceof Error && !isKiosk) {
    return error.message || fallback;
  }
  return fallback;
}
