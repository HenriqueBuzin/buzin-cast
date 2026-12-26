"""Independent PCM onset/tail checks for synthetic AAC conversion exports."""
import array
import json
import math
import struct
import subprocess
from pathlib import Path


def audio_edit_windows(path, rate):
    """Read the actual presentation intervals, not decoder padding at the last AAC packet."""
    def boxes(data):
        at=0
        while at<len(data):
            size,kind=struct.unpack_from('>I4s',data,at);header=8
            if size==1:size=struct.unpack_from('>Q',data,at+8)[0];header=16
            elif size==0:size=len(data)-at
            if not header<=size<=len(data)-at:raise AssertionError('Invalid MP4 box size')
            yield kind,data[at+header:at+size]
            at+=size
    def child(data, kind):
        for name,body in boxes(data):
            if kind==name:return body
        raise AssertionError('Missing MP4 box: '+kind.decode('ascii'))
    def timescale(header):
        if header[0] not in (0,1):raise AssertionError('Unsupported MP4 header version')
        return struct.unpack_from('>I',header,12 if header[0]==0 else 20)[0]
    movie=child(memoryview(Path(path).read_bytes()),b'moov')
    movie_scale=timescale(child(movie,b'mvhd'))
    if not movie_scale:raise AssertionError('Missing movie clock')
    audio=next(track for kind,track in boxes(movie) if kind==b'trak' and child(child(track,b'mdia'),b'hdlr')[8:12]==b'soun')
    if timescale(child(child(audio,b'mdia'),b'mdhd'))!=rate:
        raise AssertionError('AAC media clock must use decoded PCM sample units')
    elst=child(child(audio,b'edts'),b'elst')
    version=elst[0]
    if version not in (0,1):raise AssertionError('Unsupported MP4 edit list version')
    count=struct.unpack_from('>I',elst,4)[0];entry_size=20 if version else 12
    if not count or len(elst)!=8+count*entry_size:raise AssertionError('Invalid MP4 edit list')
    windows=[];cursor=0
    for index in range(count):
        duration,media,playback=struct.unpack_from('>QqI' if version else '>IiI',elst,8+index*entry_size)
        if not duration or media<-1 or playback!=65536:raise AssertionError('Invalid AAC presentation edit')
        if media>=0:windows.append((cursor/movie_scale,(cursor+duration)/movie_scale))
        cursor+=duration
    if not windows:raise AssertionError('Missing audible AAC presentation')
    return windows


def check_audio_presentation(converted,source,ffmpeg,ffprobe,*,repetitions=1,gap=False):
    def probe(path,options):
        return json.loads(subprocess.check_output([str(ffprobe),'-v','error',*options,'-of','json',str(path)],timeout=30))
    def decode(path):
        stream=probe(path,['-select_streams','a:0','-show_streams'])['streams'][0];rate=int(stream['sample_rate'])
        frames=probe(path,['-select_streams','a:0','-show_frames','-show_entries','frame=pts_time,nb_samples'])['frames']
        video=probe(path,['-select_streams','v:0','-show_frames','-show_entries','frame=pts_time']).get('frames',[])
        video_start=float(video[0]['pts_time']) if video else 0
        samples=array.array('h',subprocess.check_output([str(ffmpeg),'-v','error','-i',str(path),'-map','0:a:0','-ar',str(rate),'-ac','2','-f','s16le','-'],timeout=30))
        if not frames or len(samples)!=2*sum(int(f['nb_samples']) for f in frames):
            raise AssertionError('Decoded PCM and frame timestamps disagree')
        return rate,frames,video_start,samples
    def onset(samples,rate):
        for i,value in enumerate(samples):
            if abs(value)>500:return (i//2)/rate
        raise AssertionError('Synthetic audio lost its onset')
    def rms(samples):
        if not samples:raise AssertionError('Missing synthetic PCM tail')
        return math.sqrt(sum(value*value for value in samples)/len(samples))/32768
    input_rate,input_frames,input_video,original=decode(source)
    output_rate,output_frames,output_video,result=decode(converted)
    # Stream start_time may refer to an un-emitted Vorbis preroll packet.
    # Use the first actual decoded frame instead of counting preroll as sound.
    input_audio=float(input_frames[0]['pts_time']);output_audio=float(output_frames[0]['pts_time'])
    difference=(onset(result,output_rate)+output_audio-output_video)-(onset(original,input_rate)+input_audio-input_video)
    # Matroska/Vorbis timestamps and first decoded blocks have millisecond
    # granularity on JB. This still rejects the 43/46 ms AAC priming regression.
    if abs(difference)>.005:raise AssertionError(f'AAC presentation onset moved by {difference*1000:.3f} ms')
    windows=audio_edit_windows(converted,output_rate)
    start,end=windows[0][0],windows[-1][1]
    if abs(start-output_audio)>.005:raise AssertionError('AAC edited start and decoded onset timestamp disagree')
    # Decode may return all 1024 samples of a final AAC access unit even
    # when its edit ends earlier. Reconstruct the actual movie presentation
    # from decoded timestamps and clip only to the explicit edit intervals.
    frames_count=round((end-start)*output_rate)
    if not 0<frames_count<=30*output_rate:raise AssertionError('Unexpected synthetic presentation duration')
    presented=array.array('h',[0])*(frames_count*2)
    offset=0
    for frame in output_frames:
        count=int(frame['nb_samples']);position=round((float(frame['pts_time'])-start)*output_rate)
        for left,right in windows:
            lo=max(position,round((left-start)*output_rate),0)
            hi=min(position+count,round((right-start)*output_rate),frames_count)
            if hi>lo:presented[lo*2:hi*2]=result[(offset+lo-position)*2:(offset+hi-position)*2]
        offset+=count
    source_end=float(input_frames[-1]['pts_time'])+int(input_frames[-1]['nb_samples'])/input_rate
    expected=source_end-input_audio+(repetitions-1)*8
    frame_difference=(end-start-expected)*48000
    if abs(frame_difference)>repetitions*48000*.008:raise AssertionError('AAC presentation retained padding or dropped its tail: '+str(frame_difference)+' frames')
    source_tail=rms(original[-input_rate//50*2:]);output_tail=rms(presented[-output_rate//50*2:])
    if source_tail<.02 or not .5<output_tail/source_tail<2:raise AssertionError('AAC source tail was truncated or replaced by padding')
    report={'onset_difference_ms':round(difference*1000,4),'presented_duration_difference_frames':round(frame_difference,4),'tail_rms_ratio':round(output_tail/source_tail,4)}
    def interval(left,right):
        return presented[max(0,round((left-start)*output_rate))*2:max(0,round((right-start)*output_rate))*2]
    if repetitions>1:
        quiet=maximum=0
        window=interval(7.85,8.15)
        for i in range(0,len(window),2):
            quiet=quiet+1 if max(abs(window[i]),abs(window[i+1]))<300 else 0;maximum=max(maximum,quiet)
        source_gap=max(0,8-(source_end-input_video))
        if maximum/output_rate>source_gap+.01:raise AssertionError('AAC priming remained beyond the source period gap')
        report['period_boundary_silence_ms']=round(maximum*1000/output_rate,4)
        report['source_period_gap_ms']=round(source_gap*1000,4)
        report['extra_boundary_silence_ms']=round((maximum/output_rate-source_gap)*1000,4)
    if gap:
        middle=interval(4.15,4.35);before=interval(3.5,3.7);after=interval(4.8,5)
        if rms(middle)>.005 or min(rms(before),rms(after))<.03:raise AssertionError('PCM timestamp gap was not preserved as silence')
        report['timestamp_gap']='half-second silent gap retained between tones'
    return report
