import React, {useEffect, useMemo, useState} from 'react';
// eslint-disable-next-line @amazon-devices/kepler/sdl-package-version-check-imports -- Type only across the two Vega runtimes.
import type {IComponentInstance} from '@amazon-devices/react-native-kepler';
import AirPlayAudioPanel, {AirPlayAudioSnapshot} from './AirPlayAudioPanel';
import {createAirPlayMediaControls} from './airPlayMediaControls';
import {NowPlaying, updateNowPlaying} from './airPlayNowPlaying';
import Network from './turbo-modules/BuzinNetwork';

// The combined listener continues consuming RTSP, PIN and approval messages.
// This view owns only the current music display and the sender's transport keys.
export default function AirPlayHubMusic({component, blocked}: {
  component?: IComponentInstance;
  blocked: boolean;
}) {
  const [snapshot, setSnapshot] = useState<AirPlayAudioSnapshot>({phase: 'waiting', seconds: 0});
  const [track, setTrack] = useState<NowPlaying>({});
  const controls = useMemo(() => createAirPlayMediaControls(component), [component]);
  useEffect(() => {
    const refresh = () => {
      try {
        const state: AirPlayAudioSnapshot = JSON.parse(Network.getAirPlayAudioState());
        if (!state.musicActive) {return;}
        setSnapshot(state);
        const update = Network.pollAirPlayNowPlaying();
        if (update) {setTrack(current => updateNowPlaying(current, update));}
      } catch {
        setSnapshot({phase: 'error', seconds: 0});
      }
    };
    refresh();
    const timer = setInterval(refresh, 250);
    return () => clearInterval(timer);
  }, []);
  useEffect(() => () => controls.clear(), [controls]);
  useEffect(() => {
    controls.update(!blocked && snapshot.remoteReady ? snapshot.remoteSession : undefined, snapshot.phase, track);
  }, [controls, blocked, snapshot, track]);
  return <AirPlayAudioPanel compact snapshot={snapshot} track={track} blocked={blocked} />;
}
