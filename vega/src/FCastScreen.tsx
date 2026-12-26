/* eslint-disable @amazon-devices/kepler/sdl-package-version-check-imports -- OS 2.0 system video surface. */
import TvButton from './TvButton';
import RecordingButton from './RecordingButton';
import RelaySenderControls from './RelaySenderControls';
import ConnectionApprovalPrompt from './ConnectionApprovalPrompt';
import React, {useCallback, useEffect, useRef, useState} from 'react';
import {AppState, StyleSheet, Text, View} from 'react-native';
import {KeplerVideoSurfaceView} from '@amazon-devices/react-native-w3cmedia';
import {createCastV2Receiver} from './castV2Receiver';
import {createFCastReceiver} from './fcastReceiver';
import {createAirPlayReceiver, RelayView} from './airplayReceiver';
import {createDlnaReceiver, DlnaPhotoView} from './dlnaReceiver';
import type {ConnectionApprovalRequest} from './connectionApproval';
import {SubtitleButton, SubtitleCaption, SubtitleNotice, usePlaybackSubtitles} from './PlaybackSubtitles';
import type {PlaybackSnapshot} from './playbackSession';
import VideoViewport from './VideoViewport';
import {MAX_NETWORK_RETRIES} from './playbackSession';
import DlnaPhotoViewer from './DlnaPhotoViewer';
import DownloadButton from './DownloadButton';
import Network from './turbo-modules/BuzinNetwork';

const titles = {
  fcast: 'FCast v2 experimental',
  castv2: 'Cast V2 experimental',
  airplay: 'AirPlay por URL experimental',
  mirror: 'Vídeo AirPlay experimental',
  relay: 'Receber retransmissão Buzin',
  dlna: 'DLNA experimental',
};

export default function FCastScreen({onBack, protocol = 'fcast'}: {onBack: () => void; protocol?: keyof typeof titles}) {
  const receiver = useRef<(Pick<ReturnType<typeof createFCastReceiver>, 'attachSurface' | 'detachSurface' | 'togglePause' | 'stop'> &
    Partial<Pick<ReturnType<typeof createDlnaReceiver>, 'photoDisplayed' | 'navigatePhoto' | 'closePhoto' | 'answerApproval'>> &
    Partial<Pick<ReturnType<typeof createAirPlayReceiver>, 'getDownloadUrl'>>) | null>(null);
  const [port, setPort] = useState(46899);
  const [token, setToken] = useState<number | null>(null);
  const [snapshot, setSnapshot] = useState<PlaybackSnapshot | null>(null);
  const [photo, setPhoto] = useState<DlnaPhotoView | null>(null);
  const [approval, setApproval] = useState<ConnectionApprovalRequest | null>(null);
  const [listening, setListening] = useState(false);
  const [failed, setFailed] = useState(false);
  const [pin, setPin] = useState('');
  const [relay, setRelay] = useState<RelayView | null>(null);
  const [focus, setFocus] = useState('back');
  const [mediaSaving] = useState(() => Network.supportsMediaSaving());
  const movePhoto = useCallback((delta: -1 | 1) => receiver.current?.navigatePhoto?.(delta), []);
  const subtitleMedia = protocol !== 'mirror' && protocol !== 'relay' && !photo && snapshot && ['playing', 'paused'].includes(snapshot.state) ? token : null;
  const subtitles = usePlaybackSubtitles(subtitleMedia);
  useEffect(() => {
    try {
      const onFailure = () => setFailed(true);
      const onListening = (activePort?: number) => {setPort(activePort || 46899); setListening(true);};
      receiver.current = protocol === 'fcast'
        ? createFCastReceiver(setToken, setSnapshot, onFailure, onListening, setApproval)
        : protocol === 'castv2'
        ? createCastV2Receiver(setToken, setSnapshot, onFailure, onListening, setApproval)
        : protocol === 'dlna'
        ? createDlnaReceiver(setToken, setSnapshot, onFailure, onListening, setPhoto, setApproval)
        : createAirPlayReceiver(setToken, setSnapshot, onFailure, onListening, protocol === 'relay' || protocol === 'mirror' ? protocol : 'url', setPin, setApproval, setRelay);
    } catch {
      setFailed(true);
    }
    const subscription = AppState.addEventListener('change', (state) => {
      if (state !== 'active') {
        onBack();
      }
    });
    return () => {
      subscription.remove();
      receiver.current?.stop();
      receiver.current = null;
    };
  }, [onBack, protocol]);
  return (
    <View style={styles.screen}>
      <Text style={styles.title}>{titles[protocol]}</Text>
      {photo ? (
        <DlnaPhotoViewer
          photo={photo}
          state={snapshot?.state}
          blocked={!!approval}
          viewportStyle={styles.video}
          onMove={movePhoto}
          onClose={() => receiver.current?.closePhoto?.()}
          onDisplayed={(current, success) => receiver.current?.photoDisplayed?.(current, success)}
        />
      ) : token === null ? (
        <View style={styles.waiting}>
          {(protocol !== 'relay' || !listening || failed) && (
            <Text style={styles.details}>
              {failed
                ? 'Não foi possível iniciar o receptor.'
                : listening
                ? `Aguardando mídia na porta TCP ${port}.`
                : 'Preparando reprodução…'}
            </Text>
          )}
          {protocol === 'relay' && relay ? (
            relay.phase === 'waiting' ? <>
              <Text style={styles.details}>No Buzin Cast emissor, abra a retransmissão e informe o endereço e o código.</Text>
              <Text style={styles.pin}>{relay.address}</Text>
              <Text style={styles.pin}>{relay.code.match(/.{1,4}/g)?.join('-')}</Text>
            </> : (
              <Text style={styles.details}>
                {relay.phase === 'expired' ? 'Código expirado. Volte e abra o receptor novamente.'
                  : relay.phase === 'error' ? 'A retransmissão foi interrompida.'
                  : relay.phase === 'ended' ? 'Retransmissão concluída.'
                  : 'Aguardando vídeo do emissor.'}
              </Text>
            )
          ) : protocol !== 'relay' && <Text style={styles.details}>
            {protocol === 'fcast'
              ? 'Conexão manual pela rede local, sem PIN ou TLS. Descoberta FCast v2 por DNS-SD. Áudio, vídeo e HLS/DASH experimentais.'
              : protocol === 'castv2'
              ? 'Áudio e vídeo por URL com emissores compatíveis com o receptor experimental. O Google Cast oficial exige autenticação de dispositivo.'
              : protocol === 'mirror'
              ? 'Selecione o receptor no emissor e digite o PIN quando solicitado.'
              : protocol === 'dlna'
              ? 'Selecione o receptor DLNA no emissor conectado à mesma rede.'
              : 'Somente URLs por conexão manual na rede local. Sem descoberta, PIN ou espelhamento de tela/áudio nesta etapa.'}
          </Text>}
          {protocol === 'mirror' && listening && !failed && pin !== '' && (
            <Text style={styles.pin}>PIN {pin}</Text>
          )}
          <Text style={styles.details}>Voltar desativa este receptor.</Text>
        </View>
      ) : (
        <VideoViewport style={styles.video}>
          <KeplerVideoSurfaceView
            key={token}
            style={StyleSheet.absoluteFill}
            scalingmode="fit"
            onSurfaceViewCreated={(handle: string) =>
              receiver.current?.attachSurface(token, handle)
            }
            onSurfaceViewDestroyed={(handle: string) =>
              receiver.current?.detachSurface(token, handle)
            }
          />
          {subtitleMedia !== null && <SubtitleCaption text={subtitles.caption(snapshot?.seconds ?? 0)} />}
        </VideoViewport>
      )}
      {!photo && <Text style={styles.details}>
        {snapshot
          ? `${
              snapshot.retryAttempt
                ? `Reconectando (${snapshot.retryAttempt}/${MAX_NETWORK_RETRIES})…`
                : snapshot.state === 'error'
                ? 'Falha de reprodução'
                : snapshot.state === 'loading'
                ? 'Preparando reprodução…'
                : snapshot.state === 'paused'
                ? 'Pausado'
                : snapshot.state === 'ended'
                ? 'Concluído'
                : 'Reproduzindo'
            } • ${snapshot.seconds.toFixed(1)} s`
          : ''}
      </Text>}
      {approval && (
        <ConnectionApprovalPrompt
          key={approval.id}
          request={approval}
          protocol={protocol === 'fcast' ? 'FCast' : protocol === 'castv2' ? 'Cast V2' : protocol === 'dlna' ? 'DLNA' : 'AirPlay'}
          onAnswer={(id, allow) => receiver.current?.answerApproval?.(id, allow)}
        />
      )}
      {protocol === 'mirror' && listening && !failed && <RelaySenderControls disabled={!!approval} />}
      {subtitleMedia !== null && <SubtitleNotice link={subtitles.link} message={subtitles.message} />}
      <View style={styles.actions}>
        {mediaSaving && protocol === 'mirror' && listening && !failed && <RecordingButton disabled={!!approval} />}
        {mediaSaving && protocol === 'airplay' && listening && !failed && (
          <DownloadButton
            blocked={!!approval}
            url={snapshot && ['playing', 'paused'].includes(snapshot.state) ? receiver.current?.getDownloadUrl?.() : undefined}
          />
        )}
        {subtitleMedia !== null && <SubtitleButton label={subtitles.label} onPress={subtitles.select} />}
        {(token === null || protocol === 'mirror' || protocol === 'relay' ? ['back'] : ['pause', 'back']).map((id) => (
          <TvButton
            key={id}
            role="button"
            accessibilityHint={
              id === 'back'
                ? 'Desativa o receptor e retorna à lista de receptores'
                : 'Pausa ou retoma a transmissão'
            }
            hasTVPreferredFocus={id === 'back' && !approval}
            onFocus={() => setFocus(id)}
            onBlur={() => setFocus('')}
            onPress={
              id === 'back' ? onBack : () => receiver.current?.togglePause()
            }
            style={[styles.button, focus === id && styles.focused]}>
            <Text style={styles.label}>
              {id === 'back'
                ? 'Desativar e voltar'
                : snapshot?.state === 'paused'
                ? 'Retomar'
                : 'Pausar'}
            </Text>
          </TvButton>
        ))}
      </View>
    </View>
  );
}
const styles = StyleSheet.create({
  screen: {
    flex: 1,
    backgroundColor: '#081323',
    padding: 24,
    alignItems: 'center',
  },
  title: {color: 'white', fontSize: 26, marginBottom: 12},
  pin: {color: 'white', fontSize: 36, fontWeight: 'bold'},
  waiting: {flex: 1, maxWidth: 820, justifyContent: 'center', gap: 20},
  video: {width: '80%', flex: 1, backgroundColor: 'black'},
  details: {
    color: '#B7C9DD',
    fontSize: 20,
    textAlign: 'center',
    marginVertical: 10,
  },
  actions: {flexDirection: 'row', gap: 24},
  button: {
    paddingVertical: 10,
    paddingHorizontal: 28,
    borderWidth: 3,
    borderColor: 'transparent',
    borderRadius: 12,
    backgroundColor: '#18334F',
  },
  focused: {borderColor: '#69D8FF', backgroundColor: '#245578'},
  label: {color: 'white', fontSize: 24},
});
