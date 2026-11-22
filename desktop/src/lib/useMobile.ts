import { useEffect, useState } from 'react';

const MOBILE_QUERY = '(max-width: 768px)';

/** 监听移动端竖屏断点（<= 768px）；测试环境无 matchMedia 时默认返回 false（保持桌面测试稳定）。 */
export function useMobile(): boolean {
  const [mobile, setMobile] = useState<boolean>(() => {
    if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') return false;
    return window.matchMedia(MOBILE_QUERY).matches;
  });

  useEffect(() => {
    if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') return;
    const media = window.matchMedia(MOBILE_QUERY);
    const update = () => setMobile(media.matches);
    update();
    media.addEventListener?.('change', update);
    return () => media.removeEventListener?.('change', update);
  }, []);

  return mobile;
}
