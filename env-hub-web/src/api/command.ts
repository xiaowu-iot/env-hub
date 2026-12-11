import type { Id, Page, PageParams } from '@/types/common'
import type { CommandCatalog, CommandDetail, CommandQuery, CommandSendForm } from '@/types/command'
import { http } from './http'
import { commandIdOf } from './ledger'

/** 命令中心：按版本的命令目录、下发、记录（带筛选）、详情（带时间线） */
export const commandCenterApi = {
  catalog: (dauId: Id) => http.get<CommandCatalog>('/commands/catalog', { dauId }),
  send: async (form: CommandSendForm) =>
    commandIdOf(await http.post<{ commandId: Id } | Id>('/commands', form)),
  page: (query: CommandQuery & PageParams) => http.get<Page<CommandDetail>>('/commands', query),
  get: (id: Id) => http.get<CommandDetail>(`/commands/${id}`, undefined, { silent: true }),
}
