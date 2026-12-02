/**
 * 工作台纯逻辑：步骤顺序、固定验收清单元数据、追加项校验与验收分组。
 * 规则与桌面后端 `src-tauri/src/workbench/profile.rs` 保持一致；本文件不依赖 Tauri，可直接单测。
 */
import type { ReviewItem, StepStatus } from '../types';

/** 单步最大尝试次数（首次 + 重试 1 次，共 2 次）。 */
export const STEP_MAX_ATTEMPTS = 2;
/** 模型可在程序固定清单之外追加的验收项上限。 */
export const MAX_APPENDED_ACCEPT = 8;

export interface WorkbenchStep {
  id: string;
  label: string;
  hint: string;
}

/** 步骤顺序（对齐验收：盘点 → 读卡分析 → 阶段要求 → 世界书 → 正则+开场白 → 验收修正 → 保存）。 */
export const WORKBENCH_STEPS: WorkbenchStep[] = [
  { id: 'inventory', label: '盘点', hint: '程序统计部件与协议' },
  { id: 'read_analyze', label: '读卡分析', hint: '精读 + 结构分析 + 契约' },
  { id: 'sheets_guide', label: '阶段要求', hint: '四阶段要求（不含记录表）' },
  { id: 'book', label: '世界书', hint: '条目改写/关闭/新增' },
  { id: 'regex_opening', label: '正则+开场白', hint: '正则适配（开场白原样保留）' },
  { id: 'review_fix', label: '验收修正', hint: '固定清单 + 追加项评审回修' },
  { id: 'save', label: '保存', hint: '落盘工作台结果' },
];

/** 模型驱动的流水线步骤 id（盘点由程序统计、保存由前端按钮触发，都不在此列）。 */
export const PIPELINE_STEP_IDS = ['read_analyze', 'sheets_guide', 'book', 'regex_opening', 'review_fix'] as const;

/** 一键初始化会跑的完整步骤序列：盘点 + 模型驱动步骤。 */
export const INIT_STEP_IDS: string[] = ['inventory', ...PIPELINE_STEP_IDS];

/**
 * 续跑：返回一键初始化还该跑的步骤（已成功的跳过）。
 * 与后端 `workbench_init` 的跳过规则一致；`force` 为真时从头全跑。
 */
export function pendingSteps(statuses: StepStatus[], force = false): string[] {
  if (force) return [...INIT_STEP_IDS];
  const done = new Set(statuses.filter((status) => status.state === 'success').map((status) => status.id));
  return INIT_STEP_IDS.filter((id) => !done.has(id));
}

/** 是否存在可续跑的进度（至少一步已成功）。 */
export function hasResumePoint(statuses: StepStatus[]): boolean {
  return statuses.some((status) => status.state === 'success');
}

/** 汇总一轮里降级/失败的步骤，给用户一句能看懂的失败原因。 */
export function failureSummary(statuses: StepStatus[], ids: string[]): string {
  const map = stepStatusMap(statuses);
  return ids
    .map((id) => {
      const status = map[id];
      const label = WORKBENCH_STEPS.find((step) => step.id === id)?.label ?? id;
      return `${label}：${status?.reason ?? '未知原因'}`;
    })
    .join('；');
}

/** 程序内置固定验收项标题（与后端 `fixed_accept_titles` 一致，模型不可增删）。 */
export const FIXED_ACCEPT_TITLES: string[] = [
  '阶段要求齐全',
  '正文要求写明 <contents>',
  '阶段要求和世界书用统一标签',
  '开场白原样保留',
];

export interface RejectedAccept {
  item: string;
  reason: string;
}

export interface AcceptVerdict {
  accepted: string[];
  rejected: RejectedAccept[];
}

const OUT_OF_SCOPE: { keywords: string[]; reason: string }[] = [
  { keywords: ['预设'], reason: '聊天预设文件（条目与预设正则）不在工作台产出范围' },
  { keywords: ['初遇剧情', '新增剧情', '改写剧情', '开场白剧情'], reason: '开场白剧情文字与原卡内容不归本步改' },
  { keywords: ['变量结构', '新增变量', 'MVU 结构'], reason: '变量结构不在改造范围' },
  { keywords: ['出图', '立绘', '画风', '插图'], reason: '出图不在工作台产出范围' },
];

/** 验收项允许落地的产出对象关键词；不含任一关键词的条目视为不可执行的模糊项。 */
const CONCRETE_TARGETS = [
  '阶段要求', '构思', '正文', '填表', '总结', '记录表', '表', '世界书', '条目', '关键词',
  '正则', '标签', 'content', 'options', 'status', '开场白', '选项', '状态栏', '变量', '列',
];

/** 追加项是否要求正文标签「content 与 contents 双兼容」（旧标签兼容只允许作为正则兜底规则存在）。 */
export function requiresDualContentTags(text: string): boolean {
  const legacy = text.includes('<content>') || text.includes('</content>');
  const modern = text.includes('<contents>') || text.includes('</contents>');
  return legacy && modern;
}

function outOfScopeReason(item: string): string | null {
  for (const rule of OUT_OF_SCOPE) {
    if (rule.keywords.some((keyword) => item.includes(keyword))) return rule.reason;
  }
  return null;
}

function hasConcreteTarget(item: string): boolean {
  return CONCRETE_TARGETS.some((keyword) => item.includes(keyword));
}

/** 校验模型提议的追加验收项：固定清单之外最多 8 条；模糊、超范围、重复项拒绝并记录原因。 */
export function classifyAcceptItems(proposed: string[], fixedTitles: string[] = FIXED_ACCEPT_TITLES): AcceptVerdict {
  const accepted: string[] = [];
  const rejected: RejectedAccept[] = [];

  for (const raw of proposed) {
    const item = raw.trim();
    if (!item) {
      rejected.push({ item: raw.trim(), reason: '验收项为空' });
      continue;
    }
    if (accepted.length >= MAX_APPENDED_ACCEPT) {
      rejected.push({ item, reason: `追加数量超过上限 ${MAX_APPENDED_ACCEPT} 条` });
      continue;
    }
    if (fixedTitles.includes(item)) {
      rejected.push({ item, reason: '与程序固定项重复' });
      continue;
    }
    if (accepted.includes(item)) {
      rejected.push({ item, reason: '与已接受的追加项重复' });
      continue;
    }
    if (item.length < 8) {
      rejected.push({ item, reason: '过于简短模糊，无法对照产出判断' });
      continue;
    }
    if (requiresDualContentTags(item)) {
      rejected.push({
        item,
        reason: '标签协议唯一 <contents>：不接受 content／contents 双兼容的验收要求，旧标签兼容只允许放在正则兜底层',
      });
      continue;
    }
    const scopeReason = outOfScopeReason(item);
    if (scopeReason) {
      rejected.push({ item, reason: scopeReason });
      continue;
    }
    if (!hasConcreteTarget(item)) {
      rejected.push({ item, reason: '缺少可落地的检查对象（阶段要求/记录表/世界书/正则/标签/开场白/选项/状态栏/变量列）' });
      continue;
    }
    accepted.push(item);
  }

  return { accepted, rejected };
}

/**
 * 锁定验收清单：返回「程序固定项 + 通过校验的追加项」。
 *
 * 前端只能传候选追加项；固定项由程序补回且顺序固定，追加项重新过
 * [classifyAcceptItems]（最多 [MAX_APPENDED_ACCEPT] 条）。与后端
 * `lock_accept_checklist` 同语义，被拒项带原因返回，不会静默丢弃。
 */
export function lockAcceptChecklist(
  proposed: string[],
  fixedTitles: string[] = FIXED_ACCEPT_TITLES,
): { accept: string[]; added: string[]; rejected: RejectedAccept[] } {
  const candidates: string[] = [];
  for (const raw of proposed) {
    const item = raw.trim();
    if (!item || fixedTitles.includes(item) || candidates.includes(item)) continue;
    candidates.push(item);
  }
  const verdict = classifyAcceptItems(candidates, fixedTitles);
  return {
    accept: [...fixedTitles, ...verdict.accepted],
    added: verdict.accepted,
    rejected: verdict.rejected,
  };
}

/** 把验收结论分成三类：程序固定项 / 模型追加项 / 被拒项。 */
export function groupReviewItems(review: ReviewItem[]): { fixed: ReviewItem[]; added: ReviewItem[]; rejected: ReviewItem[] } {
  return {
    fixed: review.filter((item) => item.source === 'fixed'),
    added: review.filter((item) => item.source === 'added'),
    rejected: review.filter((item) => item.source === 'rejected'),
  };
}

/** 步骤状态按 id 建表，便于步骤条取徽标。 */
export function stepStatusMap(statuses: StepStatus[]): Record<string, StepStatus> {
  return Object.fromEntries(statuses.map((status) => [status.id, status]));
}
