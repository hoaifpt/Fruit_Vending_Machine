import { apiRequest } from '@/api/client';

export type CustomerReportType = 'PAID_NOT_RECEIVED' | 'PRODUCT_QUALITY' | 'MACHINE_FAULT' | 'OTHER';

export interface PublicReportFormInfo {
  machineName: string;
  machineCode?: string;
  allowedTypes: CustomerReportType[];
  maxPhotos: number;
}

export interface PublicReportCreatePayload {
  type: CustomerReportType;
  orderCode?: string | null;
  description?: string | null;
  customerName?: string | null;
  customerPhone?: string | null;
  customerEmail?: string | null;
  agreedToTerms: boolean;
  website: string;
}

export interface PublicReportCreated {
  reportCode: string;
}

export const publicReportApi = {
  getFormInfo: (reportToken: string) =>
    apiRequest<PublicReportFormInfo>(`/public/report-forms/${reportToken}`, { auth: 'public' }),

  submitReport: (reportToken: string, payload: PublicReportCreatePayload, photos: File[]) => {
    const formData = new FormData();
    formData.append('report', new Blob([JSON.stringify(payload)], { type: 'application/json' }));
    photos.forEach((file) => {
      formData.append('photos', file);
    });
    return apiRequest<PublicReportCreated>(`/public/report-forms/${reportToken}/reports`, {
      auth: 'public',
      method: 'POST',
      body: formData,
    });
  },
};
