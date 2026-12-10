import { computed, nextTick, reactive, ref, type UnwrapRef } from 'vue'
import type { FormInstance } from 'element-plus'
import { ElMessage } from 'element-plus'
import type { Id } from '@/types/common'
import { t } from '@/locales'
import { deepClone } from '@/utils/clone'

/**
 * 新增 / 编辑弹窗：表单数据、校验、提交状态。返回响应式对象，模板里直接 `dialog.visible`。
 *
 * ```ts
 * const dialog = useFormDialog({ name: '', orgId: '' })
 * dialog.open()                           // 新增
 * dialog.open(row.id, { name: row.name }) // 编辑
 * await dialog.submit((form, id) => id ? api.update(id, form) : api.create(form))
 * ```
 * 表单组件上写 `:ref="dialog.bindForm"`，提交前会自动校验。
 */
export function useFormDialog<F extends object>(defaults: F) {
  const initial = deepClone(defaults)
  const visible = ref(false)
  const saving = ref(false)
  const editingId = ref<Id | null>(null)
  const form = reactive(deepClone(initial)) as UnwrapRef<F>
  let formInstance: FormInstance | undefined

  function bindForm(el: unknown): void {
    formInstance = (el as FormInstance | null) ?? undefined
  }

  function open(id: Id | null = null, values?: Partial<F>): void {
    editingId.value = id
    Object.assign(form as object, deepClone(initial), values ? deepClone(values) : {})
    visible.value = true
    void nextTick(() => formInstance?.clearValidate())
  }

  /** 校验通过后调用 action；成功关闭弹窗并返回 true */
  async function submit(
    action: (form: F, id: Id | null) => Promise<unknown>,
    successMessage = t('common.message.saved'),
  ): Promise<boolean> {
    if (formInstance && !(await formInstance.validate().catch(() => false))) return false
    saving.value = true
    try {
      await action(deepClone(form) as F, editingId.value)
      visible.value = false
      if (successMessage) ElMessage.success(successMessage)
      return true
    } catch {
      return false
    } finally {
      saving.value = false
    }
  }

  return reactive({
    visible,
    saving,
    editingId,
    form,
    editing: computed(() => editingId.value != null),
    bindForm,
    open,
    submit,
  })
}
