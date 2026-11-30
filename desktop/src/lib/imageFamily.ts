import type { ImageFamily, ImagePreset, ImagePresetMatch } from '../types';

export interface ImageServiceLike {
  endpoint?: string;
  model?: string;
  vendor?: string;
}

const SD_VENDORS = new Set(['sd', 'sd-webui', 'sdwebui', 'webui', 'comfy', 'comfyui']);

/**
 * 判定纯函数：与 core `imagegen::family_of` 同规则。
 * NAI 域名 / `nai-*` 模型 / 显式 vendor → novelai；
 * ComfyUI / SD WebUI 端点与 `sd_xl` / `stable-diffusion` 模型 → sd；
 * 其余（OpenAI / Gemini 等）→ natural。
 */
export function imageFamilyOf(service: ImageServiceLike): ImageFamily {
  const endpoint = (service.endpoint ?? '').trim().toLowerCase();
  const model = (service.model ?? '').trim().toLowerCase();
  const vendor = (service.vendor ?? '').trim().toLowerCase();

  if (
    vendor === 'novelai'
    || model.startsWith('nai')
    || endpoint.includes('novelai.net')
    || endpoint.includes('generate-image')
  ) {
    return 'novelai';
  }
  if (
    SD_VENDORS.has(vendor)
    || endpoint.includes('comfy')
    || endpoint.includes(':7860')
    || endpoint.includes(':8188')
    || model.includes('sd_xl')
    || model.includes('sdxl')
    || model.includes('stable-diffusion')
    || model.endsWith('.safetensors')
  ) {
    return 'sd';
  }
  return 'natural';
}

/** 小写族名解析；拼写不认识返回 null（按缺少归属处理，不静默套用）。 */
export function familyFromString(value: string | null | undefined): ImageFamily | null {
  switch ((value ?? '').trim().toLowerCase()) {
    case 'novelai':
      return 'novelai';
    case 'sd':
    case 'sdwebui':
    case 'sd-webui':
    case 'webui':
    case 'comfy':
    case 'comfyui':
      return 'sd';
    case 'natural':
    case 'openai':
    case 'gemini':
      return 'natural';
    default:
      return null;
  }
}

export function presetFamilyOfRaw(raw: unknown): ImageFamily | null {
  if (raw && typeof raw === 'object' && !Array.isArray(raw)) {
    const family = (raw as Record<string, unknown>).family;
    if (typeof family === 'string') return familyFromString(family);
  }
  return null;
}

/** 从风格库 JSON 解析预设；缺字段回退空值。 */
export function parseImagePreset(name: string, raw: unknown): ImagePreset {
  const object = raw && typeof raw === 'object' && !Array.isArray(raw)
    ? raw as Record<string, unknown>
    : {};
  const text = (key: string) => (typeof object[key] === 'string' ? (object[key] as string) : '');
  return {
    name,
    positive: text('prompt') || text('positive'),
    negative: text('negative'),
    size: text('size') || undefined,
    family: presetFamilyOfRaw(object),
  };
}

/**
 * 按当前后端家族过滤预设：同族可用；错配与缺少归属的条目保留在结果里但标记不可用并给出原因。
 * 与 core `filter_image_presets` 对齐。
 */
export function filterImagePresets(presets: ImagePreset[], family: ImageFamily): ImagePresetMatch[] {
  return presets.map((preset) => {
    const owner = preset.family ? familyFromString(preset.family) : null;
    if (owner && owner === family) {
      return { preset, available: true, reason: null };
    }
    if (owner) {
      return {
        preset,
        available: false,
        reason: `预设「${preset.name}」归属 ${owner}，与当前后端 ${family} 不匹配`,
      };
    }
    return {
      preset,
      available: false,
      reason: `预设「${preset.name}」缺少 family 归属，不能确认适配当前后端 ${family}`,
    };
  });
}

export interface ImageParamSet {
  negative: boolean;
  steps: boolean;
  cfg: boolean;
  sampler: boolean;
  naturalLanguage: boolean;
}

/** 不同家族在设置页跟随显示的参数集；自然语言系不显示标签采样参数。 */
export function paramSetForFamily(family: ImageFamily): ImageParamSet {
  switch (family) {
    case 'sd':
      return { negative: true, steps: true, cfg: true, sampler: true, naturalLanguage: false };
    case 'novelai':
      return { negative: true, steps: true, cfg: true, sampler: true, naturalLanguage: false };
    case 'natural':
      return { negative: false, steps: false, cfg: false, sampler: false, naturalLanguage: true };
  }
}

/** 自然语言系降级：剥掉标签权重语法，逗号转空格，压掉多余空白；与 core `strip_tag_weights` 对齐。 */
export function stripTagWeights(input: string): string {
  let text = input.replace(/\(([^()]*?):\s*[0-9.]+\)/g, '$1');
  text = text.replace(/[()[\]]/g, '');
  text = text.replace(/,/g, ' ');
  return text.trim().replace(/\s+/g, ' ');
}

/** 后端切换后，当前预设错配时回退到该家族的默认预设。 */
export const DEFAULT_PRESET_BY_FAMILY: Record<ImageFamily, ImagePreset> = {
  novelai: {
    name: '默认 NAI 标签',
    positive: '1girl, solo, looking at viewer, detailed eyes, soft lighting',
    negative: 'lowres, bad anatomy, text, watermark',
    family: 'novelai',
  },
  sd: {
    name: '默认 SD 标签',
    positive: 'masterpiece, best quality, cinematic anime illustration',
    negative: 'lowres, bad hands, text, watermark',
    family: 'sd',
  },
  natural: {
    name: '默认自然语言描述',
    positive: 'A cinematic anime illustration of a single character under soft ambient lighting.',
    negative: '',
    family: 'natural',
  },
};

/** 内置插图预设：按家族归属，避免 NAI 条目混挂 SD 标签语法。 */
export const BUILTIN_IMAGE_PRESETS: ImagePreset[] = [
  {
    name: 'NAI 动漫标签',
    positive: '1girl, solo, looking at viewer, detailed eyes, soft rim lighting',
    negative: 'lowres, bad hands, extra fingers, text, watermark',
    size: '832x1216',
    family: 'novelai',
  },
  {
    name: 'SD 厚涂',
    positive: 'masterpiece, best quality, thick painting, detailed illustration, dramatic lighting',
    negative: 'lowres, blurry, 3d render, text, watermark',
    size: '1024x1024',
    family: 'sd',
  },
  {
    name: 'SD 水彩',
    positive: 'watercolor illustration, soft washes, paper texture, pastel palette',
    negative: '3d render, photo, harsh shadows, text',
    size: '1024x1024',
    family: 'sd',
  },
  {
    name: '自然语言电影感',
    positive: 'A cinematic anime-style scene: describe the character, pose, setting, lighting and camera in full sentences.',
    negative: '',
    size: '1024x1024',
    family: 'natural',
  },
];


/** Kotlin `Illustrator.Style` 默认模板里夹在正反面之间的占位符。 */
export const STYLE_TEMPLATE_MIDDLE = '{{characters}}, {{action}}, {{setting}}, {{lighting}}';
export const STYLE_TEMPLATE_END = '{{camera}}';

/**
 * 把画风正向模板拆成正面 / 反面提示词：第一个占位符之前是正面，其余非占位符文本合为反面。
 * 对齐 Kotlin 默认模板「质量词 + 占位符 + 构图词 + {{camera}}」的结构，不另存字段。
 */
export function splitPositive(positive: string): { front: string; back: string } {
  const text = positive.trim();
  const re = /\{\{\w+\}\}/g;
  const parts: string[] = [];
  let last = 0;
  for (const match of text.matchAll(re)) {
    const matchIndex = match.index ?? 0;
    parts.push(text.slice(last, matchIndex));
    last = matchIndex + match[0].length;
  }
  parts.push(text.slice(last));
  if (parts.length === 1) {
    return { front: text, back: '' };
  }
  const tidy = (value: string) => value.replace(/^[,\s]+|[,\s]+$/g, '').replace(/(,\s*){2,}/g, ', ').trim();
  const front = tidy(parts[0]);
  const back = tidy(parts.slice(1).join(', '));
  return { front, back };
}

/**
 * 把正面 / 反面提示词拼回一条 `positive` 模板。只填正面且没有占位符时原样保存（兼容旧的单条 prompt）；
 * 填了反面时按 Kotlin 默认结构插入占位符，生成时才能把场景插进中间。
 */
export function joinPositive(front: string, back: string): string {
  const tidy = (value: string) => value.replace(/^[,\s]+|[,\s]+$/g, '').trim();
  const head = tidy(front);
  const tail = tidy(back);
  if (!tail) return head;
  if (/\{\{\w+\}\}/.test(head) || /\{\{\w+\}\}/.test(tail)) {
    return [head, tail].filter(Boolean).join(', ');
  }
  return [head, STYLE_TEMPLATE_MIDDLE, tail, STYLE_TEMPLATE_END].filter(Boolean).join(', ');
}

/** Kotlin `Illustrator.Style.NEGATIVE` 默认负向。 */
export const KOTLIN_DEFAULT_NEGATIVE =
  'lowres, bad anatomy, bad hands, text, error, missing fingers, extra digit, fewer digits, '
  + 'cropped, worst quality, low quality, normal quality, jpeg artifacts, signature, watermark, username, blurry, '
  + 'nsfw, nude, child, loli';

/**
 * Kotlin `Illustrator.Styles.builtIn`：默认 / 厚涂 / 水彩 / 写实 / 像素。
 * 这些是标签模板，插图面板在 NovelAI 与 SD 家族下都可以套用；不发明新字段。
 */
export const KOTLIN_IMAGE_STYLES: ImagePreset[] = [
  {
    name: '默认',
    positive: 'masterpiece, best quality, very aesthetic, absurdres, illustration, {{characters}}, {{action}}, '
      + '{{setting}}, {{lighting}}, detailed background, cinematic lighting, depth of field, {{camera}}',
    negative: KOTLIN_DEFAULT_NEGATIVE,
  },
  {
    name: '厚涂',
    positive: 'masterpiece, best quality, painterly, thick impasto, semi-realistic, {{characters}}, {{action}}, {{setting}}, '
      + '{{lighting}}, dramatic lighting, rich colors, textured brushstrokes, {{camera}}',
    negative: KOTLIN_DEFAULT_NEGATIVE,
  },
  {
    name: '水彩',
    positive: 'masterpiece, best quality, watercolor, traditional media, soft edges, pastel colors, {{characters}}, {{action}}, '
      + '{{setting}}, {{lighting}}, paper texture, {{camera}}',
    negative: KOTLIN_DEFAULT_NEGATIVE,
  },
  {
    name: '写实',
    positive: 'photorealistic, highly detailed, realistic skin texture, {{characters}}, {{action}}, {{setting}}, {{lighting}}, '
      + 'natural lighting, sharp focus, {{camera}}',
    negative: 'cartoon, anime, illustration, painting, lowres, bad anatomy, bad hands, deformed, text, watermark, signature, '
      + 'blurry, worst quality, low quality, nsfw, nude, child',
  },
  {
    name: '像素',
    positive: 'pixel art, 16-bit, retro game style, limited palette, {{characters}}, {{action}}, {{setting}}, {{lighting}}, {{camera}}',
    negative: 'blurry, smooth shading, photorealistic, text, watermark, signature, worst quality, low quality, nsfw, nude, child',
  },
];
