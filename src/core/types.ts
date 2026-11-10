/**
 * 领域模型（与平台无关、与目标站点无关）。
 *
 * 编写约束（《开发文档》§16）：本文件不得出现任何站点域名、selector、接口路径或中文 UI 文案。
 * 站点相关的字段名与取值，一律在 `src/adapters/**` 里完成映射后传入这里。
 */

/** 归一化后的题型。映射不到的一律 `unknown`，且禁止对其作答。 */
export type QuestionType =
  | "single"
  | "multiple"
  | "judge"
  | "blank"
  | "short"
  | "calc"
  | "unknown";

/** 作业状态。`unknown` 表示没能从页面解析出来，面板必须显式提示而不是猜。 */
export type HomeworkStatus = "todo" | "done" | "expired" | "unknown";

/** 一份作业。 */
export interface Homework {
  /** 作业 id（页面/workId 参数）。 */
  workId: string;
  courseId?: string;
  classId?: string;
  title: string;
  courseName?: string;
  /** 截止时间，epoch 毫秒。解析不到则不填。 */
  deadline?: number;
  status: HomeworkStatus;
  /** 题数。列表页拿不到时留空，禁止用 0 冒充。 */
  questionCount?: number;
  /** 原始数据保底（脱敏后的字符串/对象），便于回溯解析问题。 */
  raw?: unknown;
}

/** 一个可选项。`value` 是页面实际用来标识选项的值（如 "A"、"true"），不是给人看的。 */
export interface QuestionOption {
  value: string;
  label: string;
}

/** 一道具题。 */
export interface Question {
  qid: string;
  workId: string;
  type: QuestionType;
  stem: string;
  options: QuestionOption[];
  /** 填空题空数，拿不到时留空（不要假定为 1）。 */
  blanks?: number;
  /** 图片资源地址；存在时 v1 标记为"需人工处理"。 */
  images?: string[];
  raw?: unknown;
}

/** 答案来源。 */
export type AnswerSource = "ai" | "bank" | "manual";

/** 置信度分级。 */
export type Confidence = "high" | "medium" | "low" | "unknown";

/** 作答草稿：还没写进页面的中间态。 */
export interface AnswerDraft {
  qid: string;
  /** 归一化后的答案文本；具体编码在写入阶段由 adapter 完成。 */
  answer: string;
  source: AnswerSource;
  confidence: Confidence;
  reason?: string;
  model?: string;
  tokens?: number;
}

/** 单题填入结果。 */
export interface FillResult {
  qid: string;
  ok: boolean;
  /** 回读到的页面实际值，用于人工排查。 */
  expected?: string;
  error?: string;
}

/** 作业枚举的汇总，供面板顶部展示（"还有 N 个作业没交"）。 */
export interface ScanSummary {
  total: number;
  todo: number;
  done: number;
  expired: number;
  unknown: number;
  /** 最近一个未交作业的截止时间，epoch 毫秒。 */
  nearestDeadline?: number;
  /** 拉了但失败的课程数（单课失败不阻断整体）。 */
  failedCourses: number;
}

/** 空汇总，避免各处手写零值。 */
export function emptySummary(): ScanSummary {
  return { total: 0, todo: 0, done: 0, expired: 0, unknown: 0, failedCourses: 0 };
}
