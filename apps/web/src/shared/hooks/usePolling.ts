import { useEffect, useRef, useState } from 'react';

export function usePolling(callback: () => void | Promise<void>, intervalMs: number | null, enabled = true): void {
  const savedCallback = useRef(callback);

  useEffect(() => {
    savedCallback.current = callback;
  }, [callback]);

  useEffect(() => {
    if (!enabled || intervalMs === null || intervalMs <= 0) return;
    const id = window.setInterval(() => {
      void savedCallback.current();
    }, intervalMs);
    return () => window.clearInterval(id);
  }, [intervalMs, enabled]);
}

export function useRateLimitCooldown(): {
  cooldownSeconds: number;
  startCooldown: (seconds: number | null | undefined) => void;
} {
  const [cooldownSeconds, setCooldownSeconds] = useState(0);

  useEffect(() => {
    if (cooldownSeconds <= 0) return;
    const id = window.setInterval(() => {
      setCooldownSeconds((prev) => (prev <= 1 ? 0 : prev - 1));
    }, 1000);
    return () => window.clearInterval(id);
  }, [cooldownSeconds]);

  const startCooldown = (seconds: number | null | undefined) => {
    const safe = seconds && seconds > 0 ? seconds : 5;
    setCooldownSeconds(safe);
  };

  return { cooldownSeconds, startCooldown };
}
