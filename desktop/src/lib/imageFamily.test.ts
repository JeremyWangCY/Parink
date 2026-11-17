import { describe, expect, it } from 'vitest';
import {
  BUILTIN_IMAGE_PRESETS,
  DEFAULT_PRESET_BY_FAMILY,
  familyFromString,
  filterImagePresets,
  imageFamilyOf,
  paramSetForFamily,
  parseImagePreset,
  presetFamilyOfRaw,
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
