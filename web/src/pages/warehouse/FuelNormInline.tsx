import { App, Button, Divider, Flex, InputNumber, Popconfirm, Typography } from 'antd'
import { useState } from 'react'
import { useTranslation } from 'react-i18next'
import { hasPermission, useSession } from '../../api/auth'
import { errorMessage } from '../../api/formErrors'
import { useDeleteFuelNorm, useFuelNorms, useSaveFuelNorm } from '../../api/warehouse'

/**
 * Норма палива в картці типу обладнання або одиниці (одиниця перекриває тип): л/мотогодину й допуск.
 * Видно з «Склад: перегляд», змінювати — з «Склад: надходження». Зберігається окремо від форми.
 */
export function FuelNormInline({ assetId, assetTypeId }: { assetId?: string; assetTypeId?: string }) {
  const { t } = useTranslation()
  const { message } = App.useApp()
  const { data: session } = useSession()
  const canView = hasPermission(session, 'warehouse.view')
  const canManage = hasPermission(session, 'warehouse.manage')
  const norms = useFuelNorms(canView)
  const save = useSaveFuelNorm()
  const remove = useDeleteFuelNorm()
  const [draft, setDraft] = useState<{ value?: number | null; tolerance?: number | null }>({})
  if (!canView) return null
  const own = (norms.data ?? []).find((n) => (assetId ? n.assetId === assetId : n.assetTypeId === assetTypeId && !n.assetId))
  const value = draft.value !== undefined ? draft.value : (own?.litersPerHour ?? null)
  const tolerance = draft.tolerance !== undefined ? draft.tolerance : (own?.tolerancePct ?? null)
  const changed = draft.value !== undefined || draft.tolerance !== undefined
  const onError = (e: Error) => message.error(errorMessage(e, t))

  return (
    <div data-testid="fuel-norm-inline">
      <Divider titlePlacement="start">{t('fuel.normTitle')}</Divider>
      <Typography.Paragraph type="secondary">{assetId ? t('fuel.normUnitHint') : t('fuel.normTypeHint')}</Typography.Paragraph>
      <Flex gap={8} align="center" wrap>
        <InputNumber
          min={0.01}
          step={0.5}
          value={value}
          disabled={!canManage}
          placeholder={t('fuel.litersPerHour')}
          suffix={t('fuel.perHour')}
          style={{ width: 180 }}
          onChange={(v) => setDraft((d) => ({ ...d, value: v }))}
          data-testid="fuel-norm-inline-value"
        />
        <InputNumber
          min={0}
          max={100}
          value={tolerance}
          disabled={!canManage}
          placeholder="15"
          prefix="±"
          suffix="%"
          style={{ width: 120 }}
          onChange={(v) => setDraft((d) => ({ ...d, tolerance: v }))}
        />
        {canManage && (
          <Button
            disabled={!changed || value == null}
            loading={save.isPending}
            onClick={() =>
              save.mutate(
                { assetId, assetTypeId: assetId ? undefined : assetTypeId, litersPerHour: value!, tolerancePct: tolerance ?? undefined },
                {
                  onSuccess: () => {
                    setDraft({})
                    message.success(t('common.saved'))
                  },
                  onError,
                },
              )
            }
          >
            {t('common.save')}
          </Button>
        )}
        {canManage && own && (
          <Popconfirm title={t('fuel.deleteNorm')} onConfirm={() => remove.mutate(own.id, { onSuccess: () => setDraft({}), onError })}>
            <Button danger type="link">
              {t('common.delete')}
            </Button>
          </Popconfirm>
        )}
      </Flex>
    </div>
  )
}
