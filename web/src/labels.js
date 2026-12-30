export const materialStates = { PENDING: '待审核', APPROVED: '已通过', RETURNED: '已退回' }
export const parseLanguages = { CHINESE: '简体中文', SOURCE: '原文语言' }
export const aiRecommendations = { PASS: '建议通过', REVISE: '建议修改', REJECT: '建议退回' }
export const aiSeverities = { HIGH: '高风险', MEDIUM: '需核对', LOW: '建议完善' }
export const knowledgeStates = {
  DRAFT: '草稿', PENDING: '待审核', APPROVED: '待同步', RETURNED: '已退回',
  SYNCING: '同步中', SYNC_FAILED: '同步异常', SYNCED: '已同步', REFERENCE_ONLY: '业务原有 · 仅对照', SYNC_DECLINED: '不予同步',
}
export const runStates = { RUNNING: '执行中', SUCCEEDED: '已完成', PARTIAL: '部分完成', FAILED: '失败' }
export const modes = { URL: '指定网址下载', EUROPE_PMC: '文献检索', WEB: '全网搜索', UPLOAD: '手工上传', BUSINESS: '业务文献导入' }
export const resultStates = { CAPTURED: '原文已入库', DUPLICATE: '已有记录', FAILED: '获取失败',
  FILTERED: '已过滤',
  CANDIDATE: '搜索结果', METADATA: '仅来源和摘要', REMOVED: '原件已移除' }

export const relations = {
  icd10Ids: '标准 ICD-10', diseaseIds: '疾病', drugCodes: '药品', itemIds: '检验或检查项目',
  deptCode: '科室', countyUseId: '是否县用', operationIds: '手术', treatmentIds: '治疗',
  nurseIds: '护理分类', ruleIds: '关联规则',
}
export const actions = {
  PROVENANCE_SEPARATED: '分离知识出处与正文', ARCHIVED: '移出工作台', SYNC_DECLINED: '确认不予同步', SIMILAR_ACCEPTED: '核对相似资料后同意新增',
  AI_REVIEW: 'AI 知识审核', PARSE_EVIDENCE: '模型原始摘录', MODEL_PDF_EXCERPT: '模型原始摘录', REVISION_PDF_PAGES: '保存原件依据页',
  PARSED_CITATION: '解析带入出处', REVIEW_CITATION_EDITED: '审核中修订出处',
  AUTO_CLASSIFIED: '模型匹配子类', REVIEW_CLASS_CHANGED: '审核中调整知识子类',
  SOURCE_ARCHIVED: '归档来源', SOURCE_REMOVED: '移除来源', SOURCE_UNLINKED: '任务解除关联', SOURCE_HISTORY_RETAINED: '保留历史来源记录',
  CLASSIFIED: '资料分类', CREATED: '创建', UPDATED: '更新', CAPTURED: '采集入库', PARSED: '模型解析', EDITED: '保存草稿',
  CAPTURE_REUSED: '重复获取，关联已有原文',
  ORIGINAL_MERGED: '合并相同原文', ORIGINAL_MERGED_INTO: '并入保留原文',
  PENDING: '提交人工审核', APPROVED: '审核通过', RETURNED: '审核退回', SYNC_STARTED: '发起同步',
  SYNC_POSTING: '请求新增知识', SYNC_CREATE_REQUESTED: '请求新增知识', SYNC_CREATE_RECEIVED: '收到业务主键',
  SYNC_CREATED: '确认业务新增回执', SYNC_UPLOADED: '校验业务原件',
  SYNC_ATTACHED: '绑定业务原件', SYNC_REJECTED: '业务接口拒绝', SYNC_FAILED: '同步异常',
  SYNCED: '同步成功', SYNC_RESET: '复核后重新排队', SYNC_REVIEWED: '检查业务重复与差异',
  BUSINESS_WORD_ATTACHED: '补绑业务 Word 原件',
  BUSINESS_ORIGINAL_REPAIRED: '修复业务原件链接',
  SYNC_REVIEW_STALE: '业务内容变化，待重新审核', SYNC_SKIPPED: '内容一致，跳过写入',
  SYNC_PROTECTED: '业务原有知识，归入只读对照',
  SYNC_UPDATE_POSTING: '请求更新原业务记录', SYNC_UPDATED: '原业务记录已更新',
  REVISION_CREATED: '发起新版本草稿', METADATA_REVISION_CREATED: '发起出处与备注修订', ...runStates,
}

const localTime = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
})
const fullTime = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23',
})
export const date = (time, detailed = false) => time ? (detailed ? fullTime : localTime).format(time) : '—'
export function size(bytes) {
  if (bytes >= 1024 ** 3) return `${+(bytes / 1024 ** 3).toFixed(2)} GB`
  if (bytes >= 1024 ** 2) return `${+(bytes / 1024 ** 2).toFixed(1)} MB`
  if (bytes >= 1024) return `${+(bytes / 1024).toFixed(1)} KB`
  return bytes + ' B'
}
export function selection(groups) {
  return Object.entries(groups).map(([value, label]) => ({ value, label }))
}
export function scheduleText(task) {
  if (task.mode === 'UPLOAD') return '单次上传'
  if (task.scheduleMode === 'DAILY') return '每日 ' + task.dailyTime
  if (task.scheduleMode === 'ONCE') return '单次 · ' + date(task.scheduleAt)
  if (task.intervalMinutes) return '每 ' + task.intervalMinutes + ' 分钟'
  return '手动执行'
}
export const taskState = task => runStates[task.latestRun?.status] || '待执行'
export function dateRange(from, until) {
  return {
    fromTime: from ? Date.parse(from + 'T00:00:00+08:00') : null,
    untilTime: until ? Date.parse(until + 'T00:00:00+08:00') + 86400000 : null,
  }
}
export const objectId = (id) => encodeURIComponent(id)

// Stored status messages can still use the business system's legacy address label.
export function businessText(text) {
  return typeof text === 'string' ? text.replace(/(?:https?:\/\/)?192\.168\.4\.23(?:\b|(?=\/))|\b4\.23\b/g, '业务系统') : text
}
