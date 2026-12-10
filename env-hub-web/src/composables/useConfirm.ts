import { ElMessage, ElMessageBox } from 'element-plus'
import { t } from '@/locales'

/**
 * 二次确认后执行操作，成功提示。取消返回 false，失败的提示已由请求层弹出。
 */
export async function confirmAction(
  message: string,
  action: () => Promise<unknown>,
  options: { title?: string; success?: string; danger?: boolean } = {},
): Promise<boolean> {
  try {
    await ElMessageBox.confirm(message, options.title ?? t('common.message.pleaseConfirm'), {
      type: options.danger ? 'warning' : 'info',
      confirmButtonText: t('common.action.confirm'),
      cancelButtonText: t('common.action.cancel'),
      confirmButtonClass: options.danger ? 'el-button--danger' : undefined,
    })
  } catch {
    return false
  }
  try {
    await action()
    ElMessage.success(options.success ?? t('common.message.operationSucceeded'))
    return true
  } catch {
    return false
  }
}
