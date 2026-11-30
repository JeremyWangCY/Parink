import { describe, expect, it } from 'vitest';
import type { api } from './lib/api';
import type { CardSummary as GenCardSummary } from './generated/bindings/CardSummary';
import type { ChatSummary as GenChatSummary } from './generated/bindings/ChatSummary';
import type { Fix as GenFix } from './generated/bindings/Fix';
import type { GenerationRequest as GenGenerationRequest } from './generated/bindings/GenerationRequest';
import type { Message as GenMessage } from './generated/bindings/Message';
import type { ModelProfile as GenModelProfile } from './generated/bindings/ModelProfile';
import type { PromptMessage as GenPromptMessage } from './generated/bindings/PromptMessage';
import type { PromptPreview as GenPromptPreview } from './generated/bindings/PromptPreview';
import type { ReviewRecord as GenReviewRecord } from './generated/bindings/ReviewRecord';
import type { StageTotals as GenStageTotals } from './generated/bindings/StageTotals';
import type { ToolCall as GenToolCall } from './generated/bindings/ToolCall';
import type { UsageRecord as GenUsageRecord } from './generated/bindings/UsageRecord';
import type { UsageSummary as GenUsageSummary } from './generated/bindings/UsageSummary';
import type { UsageTotals as GenUsageTotals } from './generated/bindings/UsageTotals';
import type { WorldBookPreviewEntry as GenWorldBookPreviewEntry } from './generated/bindings/WorldBookPreviewEntry';
import type {
  CardSummary,
  ChatSummary,
  Message,
  ModelProfile,
  PromptPreview,
  ReviewFix,
  ReviewRecord,
  UsageRecord,
  UsageStageTotals,
  UsageSummary,
  UsageTotals,
  WorldBookPreviewEntry,
} from './types';

type AssertAssignable<To, _From extends To> = true;

// 1. 双向完全一致的核心 DTO
type _CardSummaryF2G = AssertAssignable<GenCardSummary, CardSummary>;
type _CardSummaryG2F = AssertAssignable<CardSummary, GenCardSummary>;

type _ChatSummaryF2G = AssertAssignable<GenChatSummary, ChatSummary>;
type _ChatSummaryG2F = AssertAssignable<ChatSummary, GenChatSummary>;

type _ReviewFixF2G = AssertAssignable<GenFix, ReviewFix>;
type _ReviewFixG2F = AssertAssignable<ReviewFix, GenFix>;

type _ReviewRecordF2G = AssertAssignable<GenReviewRecord, ReviewRecord>;
type _ReviewRecordG2F = AssertAssignable<ReviewRecord, GenReviewRecord>;

type _StageTotalsF2G = AssertAssignable<GenStageTotals, UsageStageTotals>;
type _StageTotalsG2F = AssertAssignable<UsageStageTotals, GenStageTotals>;

// 2. 前端主动收窄枚举字面量（'user' | 'assistant' | 'opening' 是 string 的子类型）
type _MessageF2G = AssertAssignable<GenMessage, Message>;

// 3. 后端生成类型为全量非缺失字段，前端类型对旧数据/测试保留可选标记（Gen -> Frontend）
type _ModelProfileG2F = AssertAssignable<ModelProfile, GenModelProfile>;
type _WorldBookEntryG2F = AssertAssignable<WorldBookPreviewEntry, GenWorldBookPreviewEntry>;
type _PromptPreviewG2F = AssertAssignable<PromptPreview, GenPromptPreview>;
type _PromptMessageShape = AssertAssignable<{ role: string; content: string }, GenPromptMessage>;
type _UsageRecordG2F = AssertAssignable<UsageRecord, GenUsageRecord>;
type _UsageTotalsG2F = AssertAssignable<UsageTotals, GenUsageTotals>;
type _UsageSummaryG2F = AssertAssignable<UsageSummary, GenUsageSummary>;

// 4. api.generate(...) 入参与 Rust GenerationRequest 对齐检查
type ApiGenerateArgs = Parameters<typeof api.generate>;
type ApiGeneratePayload = {
  chatId: ApiGenerateArgs[0];
  profileId: ApiGenerateArgs[1];
  userMessageId: number | null;
  replaceMessageId: number | null;
  note: string | null;
  plan: string | null;
};
type _GenReqCheck = AssertAssignable<GenGenerationRequest, ApiGeneratePayload>;
type _GenReqRev = AssertAssignable<ApiGeneratePayload, GenGenerationRequest>;

// 5. ToolCall 与 PromptMessage.tool_calls 元素契约一致性
type _ToolCallInPrompt = AssertAssignable<GenPromptMessage, { role: string; content: string; tool_calls: GenToolCall[] }>;

describe('ts-rs DTO 契约兼容性断言', () => {
  it('全部 15 个 Rust ts-rs 绑定在编译期类型断言下均与前端 types.ts / api.ts 兼容', () => {
    const checks: boolean[] = [
      true satisfies _CardSummaryF2G,
      true satisfies _CardSummaryG2F,
      true satisfies _ChatSummaryF2G,
      true satisfies _ChatSummaryG2F,
      true satisfies _ReviewFixF2G,
      true satisfies _ReviewFixG2F,
      true satisfies _ReviewRecordF2G,
      true satisfies _ReviewRecordG2F,
      true satisfies _StageTotalsF2G,
      true satisfies _StageTotalsG2F,
      true satisfies _MessageF2G,
      true satisfies _ModelProfileG2F,
      true satisfies _WorldBookEntryG2F,
      true satisfies _PromptPreviewG2F,
      true satisfies _PromptMessageShape,
      true satisfies _UsageRecordG2F,
      true satisfies _UsageTotalsG2F,
      true satisfies _UsageSummaryG2F,
      true satisfies _GenReqCheck,
      true satisfies _GenReqRev,
      true satisfies _ToolCallInPrompt,
    ];
    expect(checks.every(Boolean)).toBe(true);
    expect(checks).toHaveLength(21);
  });
});
