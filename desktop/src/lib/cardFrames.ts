import { api } from './api';
import type { FrameRuntime, ScriptLayerScript } from '../types';

const FONT_AWESOME = 'https://cdnjs.cloudflare.com/ajax/libs/font-awesome/6.5.1/css/all.min.css';

export interface HitRect {
  x: number;
  y: number;
  w: number;
  h: number;
}

let cachedRuntime: Promise<FrameRuntime> | null = null;

/** 拉取（并缓存）卡片 HTML / 脚本层所需的宿主运行脚本与骨架。 */
export function loadFrameRuntime(): Promise<FrameRuntime> {
  if (!cachedRuntime) {
    if (typeof api.frameRuntime === 'function') {
      cachedRuntime = api.frameRuntime().catch(() => ({ scripts: [], layer: '' }));
    } else {
      cachedRuntime = Promise.resolve({ scripts: [], layer: '' });
    }
  }
  return cachedRuntime;
}

/** 单元测试可重置缓存，避免跨用例污染。 */
export function resetFrameRuntimeCacheForTest(): void {
  cachedRuntime = null;
}

/** 内联脚本安全转义：`</script` -> `<\/script`（大小写不敏感）。 */
export function scriptSafe(code: string): string {
  return code.replace(/<\/script/gi, '<\\/script');
}

function usesZod(code: string): boolean {
  return /\bz\.(?:object|string|number|boolean|array|enum|union|literal|record|coerce|preprocess)\b|registerMvuSchema/.test(code);
}

/**
 * 注入到沙箱 iframe 最前方的桥接脚本：
 * iframe 在 `sandbox="allow-scripts"` 下拥有不透明 null origin，所有动作通过 `window.parent.postMessage`
 * 与宿主通信；宿主回推也通过严格的 `frameId` 标签与消息监听器校验。
 */
export function hostBridgeShim(frameId: string): string {
  const idLit = JSON.stringify(frameId);
  return `(function(){
  var FID=${idLit};
  function memStore(){
    var m=Object.create(null);
    return {
      getItem:function(k){k=String(k);return Object.prototype.hasOwnProperty.call(m,k)?m[k]:null;},
      setItem:function(k,v){m[String(k)]=String(v);},
      removeItem:function(k){delete m[String(k)];},
      clear:function(){m=Object.create(null);},
      key:function(i){var ks=Object.keys(m);return i>=0&&i<ks.length?ks[i]:null;},
      get length(){return Object.keys(m).length;}
    };
  }
  ['localStorage','sessionStorage'].forEach(function(prop){
    try{var s=window[prop];s.getItem('__parink_test__');}
    catch(_){try{Object.defineProperty(window,prop,{value:memStore(),configurable:true});}catch(__){}}
  });
  (function(){
    var needsIdb=false;
    try{
      if(window.indexedDB){var p=window.indexedDB.open('__parink_probe__',1);if(p&&p.onerror)p.onerror=function(){};}
    }catch(_){needsIdb=true;}
    if(!needsIdb)return;
    var dbs=Object.create(null);
    function mkReq(run){
      var req={result:undefined,error:null,readyState:'pending',onsuccess:null,onerror:null,onupgradeneeded:null};
      setTimeout(function(){
        try{run(req);}
        catch(e){req.error=e;req.readyState='done';if(typeof req.onerror==='function')req.onerror({target:req});}
      },0);
      return req;
    }
    function mkDb(name){
      var rec=dbs[name]||(dbs[name]={stores:Object.create(null)});
      return {
        name:name,version:1,
        objectStoreNames:{
          contains:function(n){return Object.prototype.hasOwnProperty.call(rec.stores,n);},
          get length(){return Object.keys(rec.stores).length;}
        },
        createObjectStore:function(n,opts){
          if(!rec.stores[n])rec.stores[n]={map:new Map(),keyPath:opts&&opts.keyPath||null};
          return {};
        },
        close:function(){},
        transaction:function(names){
          var tx={error:null,oncomplete:null,onerror:null,onabort:null,objectStore:function(sn){
            var st=rec.stores[sn]||(rec.stores[sn]={map:new Map(),keyPath:null});
            function done(val){
              return mkReq(function(r){
                r.result=val;r.readyState='done';
                if(typeof r.onsuccess==='function')r.onsuccess({target:r});
                if(typeof tx.oncomplete==='function')setTimeout(function(){tx.oncomplete({target:tx});},0);
              });
            }
            return {
              get:function(k){return done(st.map.has(k)?st.map.get(k):undefined);},
              put:function(v,k){var key=k!==undefined?k:(st.keyPath&&v&&typeof v==='object'?v[st.keyPath]:String(st.map.size));st.map.set(key,v);return done(key);},
              add:function(v,k){var key=k!==undefined?k:(st.keyPath&&v&&typeof v==='object'?v[st.keyPath]:String(st.map.size));st.map.set(key,v);return done(key);},
              delete:function(k){st.map.delete(k);return done(undefined);},
              clear:function(){st.map.clear();return done(undefined);},
              getAll:function(){return done(Array.from(st.map.values()));},
              getAllKeys:function(){return done(Array.from(st.map.keys()));},
              count:function(){return done(st.map.size);}
            };
          }};
          return tx;
        }
      };
    }
    var fakeIdb={
      open:function(name,ver){
        var isNew=!dbs[name];
        var db=mkDb(name);
        if(ver)db.version=ver;
        return mkReq(function(r){
          r.result=db;r.readyState='done';
          if(isNew&&typeof r.onupgradeneeded==='function')r.onupgradeneeded({target:r});
          if(typeof r.onsuccess==='function')r.onsuccess({target:r});
        });
      },
      deleteDatabase:function(name){
        delete dbs[name];
        return mkReq(function(r){r.result=undefined;r.readyState='done';if(typeof r.onsuccess==='function')r.onsuccess({target:r});});
      }
    };
    try{Object.defineProperty(window,'indexedDB',{value:fakeIdb,configurable:true});}catch(__){}
  })();
  window.ParinkHost={
    postMessage:function(raw){
      try{ window.parent.postMessage({__parinkFrame:FID,raw:String(raw)},'*'); }catch(e){}
    }
  };
  window.addEventListener('message',function(ev){
    if(ev.source!==window.parent)return;
    var msg=ev.data;
    if(!msg||msg.__parinkHost!==FID)return;
    if(msg.kind==='update'&&typeof window.__parinkUpdate==='function'){window.__parinkUpdate(msg.payload);}
    else if(msg.kind==='reply'&&typeof window.__parinkReply==='function'){window.__parinkReply(msg.id,msg.ok,msg.value);}
    else if(msg.kind==='button'&&typeof window.__parinkButton==='function'){window.__parinkButton(msg.script,msg.name);}
    else if(msg.kind==='event'&&typeof window.__parinkScriptEvent==='function'){window.__parinkScriptEvent.apply(null,[msg.name].concat(msg.args||[]));}
  });
})();`;
}

export interface BuildFrameDocOptions {
  html: string;
  data: Record<string, unknown>;
  scripts: string[];
  frameId: string;
  helpers?: ScriptLayerScript[];
  layer?: string;
}

/**
 * 拼装可放进 `<iframe sandbox="allow-scripts" srcDoc={...}>` 的完整页面（对齐 Kotlin `CardFrames.document`）。
 */
export function buildFrameDocument({
  html,
  data,
  scripts,
  frameId,
  helpers = [],
  layer = '',
}: BuildFrameDocOptions): string {
  const isLight =
    typeof document !== 'undefined' && document.documentElement.dataset.theme === 'light';
  const themeStyle = isLight
    ? ':root{color-scheme:light;--parink-page:#faf7f0;--parink-panel:#f2ede2;--parink-raised:#ffffff;--parink-text:#24201a;--parink-muted:#5c5347;--parink-accent:#2d6a4f;--parink-line:rgba(36,32,26,0.11);}html,body{margin:0;background:transparent !important;color:var(--parink-text);}'
    : ':root{color-scheme:dark;--parink-page:#121714;--parink-panel:#181e1a;--parink-raised:#1f2722;--parink-text:#edf2ee;--parink-muted:#a6b4aa;--parink-accent:#52b788;--parink-line:rgba(232,240,234,0.11);}html,body{margin:0;background:transparent !important;color:var(--parink-text);}';
  const headParts = [
    '<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">',
    `<link rel="stylesheet" href="${FONT_AWESOME}" media="print" onload="this.media='all'">`,
    `<style>${themeStyle}</style>`,
    `<script>window.__parink=${scriptSafe(JSON.stringify(data))};</script>`,
    `<script>${scriptSafe(hostBridgeShim(frameId))}</script>`,
    ...scripts.map((src) => `<script>${scriptSafe(src)}</script>`),
  ];
  const head = headParts.join('');

  if (layer) {
    const bodyParts: string[] = [`<script>${scriptSafe(layer)}</script>`];
    if (helpers.some((item) => usesZod(item.code))) {
      bodyParts.push('<script>__parinkZod()</script>');
    }
    for (const script of helpers) {
      const nameJson = scriptSafe(JSON.stringify(script.name));
      const buttonsJson = scriptSafe(JSON.stringify(script.buttons ?? []));
      bodyParts.push(`<script>window.__parinkScriptBegin&&__parinkScriptBegin(${nameJson},${buttonsJson});</script>`);
      bodyParts.push(`<script>${scriptSafe(script.code)}</script>`);
    }
    return `<!doctype html><html><head>${head}</head><body>${bodyParts.join('')}</body></html>`;
  }

  const headTag = /<head(?:\s[^>]*)?>/i.exec(html);
  if (headTag) {
    const at = headTag.index + headTag[0].length;
    return `${html.slice(0, at)}${head}${html.slice(at)}`;
  }
  const htmlTag = /<html(?:\s[^>]*)?>/i.exec(html);
  if (htmlTag) {
    const at = htmlTag.index + htmlTag[0].length;
    return `${html.slice(0, at)}<head>${head}</head>${html.slice(at)}`;
  }
  return `<!doctype html><html><head>${head}</head><body>${html}</body></html>`;
}

/** 将脚本层上报的可点矩形列表转为 CSS `clip-path: path(...)`，其余区域自动穿透到底下聊天界面。 */
export function hitRectsToClipPath(rects: HitRect[]): string | undefined {
  const segments: string[] = [];
  for (const r of rects) {
    if (!Number.isFinite(r.x) || !Number.isFinite(r.y) || !Number.isFinite(r.w) || !Number.isFinite(r.h)) continue;
    if (r.w <= 0 || r.h <= 0) continue;
    const x1 = Math.max(0, Math.floor(r.x));
    const y1 = Math.max(0, Math.floor(r.y));
    const x2 = Math.max(x1, Math.ceil(r.x + r.w));
    const y2 = Math.max(y1, Math.ceil(r.y + r.h));
    if (x2 <= x1 || y2 <= y1) continue;
    segments.push(`M${x1} ${y1}H${x2}V${y2}H${x1}Z`);
  }
  if (segments.length === 0) return undefined;
  return `path("${segments.join(' ')}")`;
}
