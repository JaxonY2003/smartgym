import request from '@/utils/request'
import type { ApiEnvelope } from '@/types/api/common'

export interface CoverInfo {
  coverAssetId: number | null
  coverUrl: string | null
  coverUrlExpiresAt: string | null
}
export type CoverCatalog = 'EQUIPMENT' | 'EXERCISES' | 'FOODS'
export type ImagePurpose = 'EQUIPMENT_COVER' | 'EXERCISE_COVER' | 'FOOD_COVER'
const purposes: Record<CoverCatalog, ImagePurpose> = { EQUIPMENT: 'EQUIPMENT_COVER', EXERCISES: 'EXERCISE_COVER', FOODS: 'FOOD_COVER' }

export interface UploadedImage {
  assetId: number
  purpose: ImagePurpose
  contentType: string
  sizeBytes: number
  width: number
  height: number
  previewUrl: string
  previewUrlExpiresAt: string
}

export async function uploadCatalogImage(catalog: CoverCatalog, file: File, progress: (percent: number) => void, signal?: AbortSignal) {
  const form = new FormData()
  form.append('file', file)
  form.append('purpose', purposes[catalog])
  const { data } = await request.post<ApiEnvelope<UploadedImage>>('/admin/media/images', form, {
    silent: true, timeout: 60_000, signal,
    onUploadProgress: (event) => progress(event.total ? Math.round(event.loaded * 100 / event.total) : 0),
  })
  return data.data
}

export async function setCatalogCover(catalog: CoverCatalog, id: number, assetId: number, signal?: AbortSignal) {
  const { data } = await request.put<ApiEnvelope<CoverInfo>>(`/admin/catalog/${catalog}/${id}/cover`, { assetId }, { silent: true, signal })
  return data.data
}

export async function removeCatalogCover(catalog: CoverCatalog, id: number, signal?: AbortSignal) {
  const { data } = await request.delete<ApiEnvelope<CoverInfo>>(`/admin/catalog/${catalog}/${id}/cover`, { silent: true, signal })
  return data.data
}

export async function refreshCatalogCover(catalog: CoverCatalog, id: number, signal?: AbortSignal): Promise<CoverInfo> {
  const { data } = await request.get<ApiEnvelope<CoverInfo>>(`${{ EQUIPMENT: '/equipment', EXERCISES: '/exercises', FOODS: '/foods' }[catalog]}/${id}`, { silent: true, signal })
  return data.data
}

export const uploadEquipmentImage = (file: File, progress: (percent: number) => void, signal?: AbortSignal) => uploadCatalogImage('EQUIPMENT', file, progress, signal)
export const setEquipmentCover = (id: number, assetId: number, signal?: AbortSignal) => setCatalogCover('EQUIPMENT', id, assetId, signal)
export const removeEquipmentCover = (id: number, signal?: AbortSignal) => removeCatalogCover('EQUIPMENT', id, signal)
export const refreshEquipmentCover = (id: number, signal?: AbortSignal) => refreshCatalogCover('EQUIPMENT', id, signal)
