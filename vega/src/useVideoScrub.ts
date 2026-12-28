import {useEffect, useRef, useState} from 'react';
import type {PlaybackSnapshot} from './playbackSession';

type Scrub = {start: number; target: number};

// Both the timeline and the surface show the same target until the decoder
// catches up. HLS can keep reporting the old timestamp while it buffers.
export function useVideoScrub(snapshot: PlaybackSnapshot, seek: (seconds: number) => boolean, enabled: boolean) {
  const [preview, setPreview] = useState<Scrub>();
  const [pending, setPending] = useState<number>();
  const current = useRef<Scrub | undefined>(undefined);
  const last = useRef<{target: number; time: number} | undefined>(undefined);
  const {seconds, seekRange: range} = snapshot;
  const available = enabled && !!range;
  useEffect(() => {
    if (available) {return;}
    current.current = undefined;
    last.current = undefined;
    setPending(undefined);
    setPreview(undefined);
  }, [available]);
  useEffect(() => {
    if (pending === undefined) {return;}
    const timeout = setTimeout(() => setPending(undefined), 3000);
    return () => clearTimeout(timeout);
  }, [pending]);
  useEffect(() => {
    if (pending !== undefined && Math.abs(seconds - pending) <= 2) {setPending(undefined);}
  }, [seconds, pending]);

  function cancel() {
    last.current = undefined;
    current.current = undefined;
    setPreview(undefined);
  }
  function begin(target = pending ?? seconds) {
    if (!available || !Number.isFinite(target)) {return;}
    last.current = undefined;
    current.current = {start: pending ?? seconds, target};
    setPreview(current.current);
    setPending(undefined);
  }
  function move(value: number, finish = false) {
    if (!range || !enabled || !Number.isFinite(value) || (!finish && !current.current)) {cancel(); return;}
    const target = Math.min(range.end, Math.max(range.start, value));
    const time = Date.now();
    // Limit expensive native seeks while dragging, always deliver the last one.
    if (last.current?.target !== target && (finish || !last.current || time - last.current.time >= 120)) {
      if (!seek(target)) {cancel(); return;}
      last.current = {target, time};
    }
    if (finish) {
      cancel();
      setPending(target);
    } else if (current.current) {
      current.current = {...current.current, target};
      setPreview(current.current);
    }
  }

  return {
    preview, seconds: preview?.target ?? pending ?? seconds,
    begin, move, cancel,
    finish: () => {if (current.current) {move(current.current.target, true);}},
    clearPending: () => setPending(undefined),
    drag: (delta: number, finish = false) => {
      if (current.current) {move(current.current.start + delta, finish);}
    },
  };
}

export type VideoScrub = ReturnType<typeof useVideoScrub>;
