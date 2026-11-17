import { describe, expect, it } from 'vitest';
import {
  BUILTIN_IMAGE_PRESETS,
  DEFAULT_PRESET_BY_FAMILY,
  familyFromString,
  filterImagePresets,
  imageFamilyOf,
  joinPositive,
  KOTLIN_IMAGE_STYLES,
  paramSetForFamily,
  parseImagePreset,
  presetFamilyOfRaw,
  splitPositive,
  stripTagWeights,
} from './imageFamily';

describe('imageFamilyOf', () => {
  it('recognizes NovelAI domain, nai model and vendor', () => {
    expect(imageFamilyOf({ endpoint: 'https://image.novelai.net', model: 'nai-diffusion-5-full' })).toBe('novelai');
    expect(imageFamilyOf({ endpoint: '', model: 'nai-diffusion-4-5-full' })).toBe('novelai');
    expect(imageFamilyOf({ endpoint: 'https://nai.example.test/ai/generate-image', model: 'x', vendor: 'novelai' })).toBe('novelai');
  });

  it('recognizes ComfyUI / SD WebUI endpoints and SD models', () => {
    expect(imageFamilyOf({ endpoint: 'http://127.0.0.1:8188', model: 'sd_xl_base_1.0.safetensors', vendor: 'comfyui' })).toBe('sd');
    expect(imageFamilyOf({ endpoint: 'http://127.0.0.1:7860', model: 'sd_xl_base_1.0', vendor: 'sd-webui' })).toBe('sd');
    expect(imageFamilyOf({ endpoint: 'https://example.test', model: 'stable-diffusion-xl-1.0' })).toBe('sd');
  });

  it('recognizes OpenAI / Gemini natural-language backends', () => {
    expect(imageFamilyOf({ endpoint: 'https://api.openai.com/v1', model: 'gpt-image-1', vendor: 'openai' })).toBe('natural');
    expect(imageFamilyOf({ endpoint: 'https://generativelanguage.googleapis.com/v1beta', model: 'gemini-2.5-flash-image', vendor: 'gemini' })).toBe('natural');
    expect(imageFamilyOf({ endpoint: 'https://api.openai.com/v1', model: 'gpt-image-1' })).toBe('natural');
  });
});

describe('familyFromString / presetFamilyOfRaw', () => {
  it('accepts aliases and rejects unknown values as null', () => {
    expect(familyFromString('comfyui')).toBe('sd');
    expect(familyFromString('openai')).toBe('natural');
    expect(familyFromString('  NOVELAI ')).toBe('novelai');
    expect(familyFromString('mystery')).toBeNull();
    expect(familyFromString(null)).toBeNull();
  });

  it('reads family from preset JSON', () => {
    expect(presetFamilyOfRaw({ family: 'sd' })).toBe('sd');
    expect(presetFamilyOfRaw({ family: 'gemini' })).toBe('natural');
    expect(presetFamilyOfRaw({})).toBeNull();
    expect(presetFamilyOfRaw(null)).toBeNull();
  });

  it('parses legacy prompt/positive fields and defaults family to null', () => {
    const preset = parseImagePreset('旧版', { prompt: '1girl, solo', negative: 'text', size: '1024x1024' });
    expect(preset.positive).toBe('1girl, solo');
    expect(preset.negative).toBe('text');
    expect(preset.family).toBeNull();
  });
});

describe('filterImagePresets', () => {
  it('keeps matching presets and marks mismatch with a reason', () => {
    const presets = [
      { name: 'NAI 标签', positive: 'a', negative: '', family: 'novelai' as const },
      { name: 'SD 标签', positive: 'b', negative: 'lowres', family: 'sd' as const },
      { name: '自然语言', positive: 'c', negative: '', family: 'natural' as const },
      { name: '旧版无归属', positive: 'd', negative: '', family: null },
    ];
    const matches = filterImagePresets(presets, 'novelai');
    expect(matches[0].available).toBe(true);
    expect(matches[0].reason).toBeNull();
    expect(matches[1].available).toBe(false);
    expect(matches[1].reason).toContain('sd');
    expect(matches[2].available).toBe(false);
    expect(matches[2].reason).toContain('natural');
    expect(matches[3].available).toBe(false);
    expect(matches[3].reason).toContain('缺少 family');
  });

  it('switches available set when family changes', () => {
    const presets = BUILTIN_IMAGE_PRESETS;
    expect(filterImagePresets(presets, 'sd').filter((m) => m.available).map((m) => m.preset.name)).toEqual(['SD 厚涂', 'SD 水彩']);
    expect(filterImagePresets(presets, 'natural').filter((m) => m.available).map((m) => m.preset.name)).toEqual(['自然语言电影感']);
  });
});

describe('paramSetForFamily', () => {
  it('SD shows negative/steps/cfg/sampler; NAI shows negative only; natural hides all tag params', () => {
    expect(paramSetForFamily('sd')).toEqual({ negative: true, steps: true, cfg: true, sampler: true, naturalLanguage: false });
    expect(paramSetForFamily('novelai')).toEqual({ negative: true, steps: false, cfg: false, sampler: false, naturalLanguage: false });
    expect(paramSetForFamily('natural')).toEqual({ negative: false, steps: false, cfg: false, sampler: false, naturalLanguage: true });
  });
});

describe('stripTagWeights', () => {
  it('removes weight markers and demotes commas to spaces', () => {
    expect(stripTagWeights('(masterpiece:1.2), best quality, [1girl], solo')).toBe('masterpiece best quality 1girl solo');
    expect(stripTagWeights('  a , b ,  c  ')).toBe('a b c');
  });
});

describe('defaultPresetForFamily', () => {
  it('returns a preset whose family matches', () => {
    (Object.keys(DEFAULT_PRESET_BY_FAMILY) as Array<keyof typeof DEFAULT_PRESET_BY_FAMILY>).forEach((family) => {
      expect(DEFAULT_PRESET_BY_FAMILY[family].family).toBe(family);
    });
  });
});


describe('splitPositive / joinPositive', () => {
  it('splits Kotlin default template into front quality tags and back composition tags', () => {
    const { front, back } = splitPositive(KOTLIN_IMAGE_STYLES[0].positive);
    expect(front).toBe('masterpiece, best quality, very aesthetic, absurdres, illustration');
    expect(back).toBe('detailed background, cinematic lighting, depth of field');
  });

  it('keeps a legacy single prompt as front with empty back', () => {
    expect(splitPositive('1girl, solo, looking at viewer')).toEqual({
      front: '1girl, solo, looking at viewer',
      back: '',
    });
  });

  it('round-trips a Kotlin-style template and inserts placeholders when back is set', () => {
    const original = KOTLIN_IMAGE_STYLES[0].positive;
    const parts = splitPositive(original);
    const joined = joinPositive(parts.front, parts.back);
    const again = splitPositive(joined);
    expect(again.front).toBe(parts.front);
    expect(again.back).toBe(parts.back);
    expect(joined).toContain('{{characters}}');
    expect(joined).toContain('{{camera}}');
  });

  it('stores front only when back is empty, even without placeholders', () => {
    expect(joinPositive('masterpiece, best quality', '')).toBe('masterpiece, best quality');
  });
});

describe('KOTLIN_IMAGE_STYLES', () => {
  it('mirrors Kotlin built-in style names and keeps positive/negative only', () => {
    expect(KOTLIN_IMAGE_STYLES.map((item) => item.name)).toEqual(['默认', '厚涂', '水彩', '写实', '像素']);
    for (const style of KOTLIN_IMAGE_STYLES) {
      expect(style.positive.length).toBeGreaterThan(0);
      expect(style.negative.length).toBeGreaterThan(0);
      expect(style).not.toHaveProperty('prefix');
      expect(style).not.toHaveProperty('suffix');
    }
  });
});

describe('parseImagePreset front/back via positive', () => {
  it('reads saved positive/negative and can split them for the editor', () => {
    const preset = parseImagePreset('雨夜霓虹', {
      positive: joinPositive('masterpiece, best quality, neon rain', 'night city, cinematic lighting'),
      negative: 'lowres, text, watermark',
      size: '832x1216',
      family: 'novelai',
    });
    expect(preset.negative).toBe('lowres, text, watermark');
    const parts = splitPositive(preset.positive);
    expect(parts.front).toBe('masterpiece, best quality, neon rain');
    expect(parts.back).toBe('night city, cinematic lighting');
  });
});
