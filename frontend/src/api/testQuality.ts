import { apiGet, apiPost } from './http'
import type { TestQualitySummaryView } from './types'

export function getPatchValidationTestQuality(validationId: number): Promise<TestQualitySummaryView> {
  return apiGet<TestQualitySummaryView>(`/api/patch-validations/${validationId}/test-quality`)
}

export function updatePatchValidationBaseline(
  validationId: number,
  baselineValidationId: number | null
): Promise<TestQualitySummaryView> {
  return apiPost<TestQualitySummaryView>(
    `/api/patch-validations/${validationId}/test-quality/baseline`,
    { baselineValidationId }
  )
}
