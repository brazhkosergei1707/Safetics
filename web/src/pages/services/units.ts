import { useAssetTypes } from '../../api/assets'
import { useProjectEquipment } from '../../api/projects'

export interface UnitOption {
  value: string
  label: string
}

/**
 * Робочі одиниці проєкту, тип яких виконує тип послуги (основна чи додаткова послуга типу). Сервер
 * перевіряє те саме (assetId: service_not_supported); тут — щоб не пропонувати невідповідні.
 */
export function useServiceUnits(projectId: string, enabled = true) {
  const equipment = useProjectEquipment(projectId, enabled)
  const types = useAssetTypes()
  const servicesByType = new Map((types.data ?? []).map((t) => [t.code, new Set(t.services.map((s) => s.serviceTypeId))]))
  return {
    loading: equipment.isPending || types.isPending,
    /** Тип робочої одиниці проєкту виконує тип послуги. */
    performs(assetId: string, serviceTypeId: string): boolean {
      const unit = (equipment.data ?? []).find((a) => a.assetId === assetId)
      return !!unit && !!servicesByType.get(unit.typeCode)?.has(serviceTypeId)
    },
    /** serviceTypeId порожній — усі робочі одиниці проєкту. */
    options(serviceTypeId?: string): UnitOption[] {
      return [
        ...new Map(
          (equipment.data ?? [])
            .filter((a) => a.category === 'primary')
            .filter((a) => !serviceTypeId || !!servicesByType.get(a.typeCode)?.has(serviceTypeId))
            .map((a) => [a.assetId, { value: a.assetId, label: [a.assetCode, a.assetName].filter(Boolean).join(' · ') }]),
        ).values(),
      ]
    },
  }
}
