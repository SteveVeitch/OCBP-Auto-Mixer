"""Off-thread artifact retrieval and known-carrier PCM scoring (requires numpy).

Carrier separation is specific to diagnostic truth, never a musical reference detector.
"""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import wave
import numpy as np

ROOT = Path(__file__).resolve().parents[2]
ADB = Path(os.environ['LOCALAPPDATA']) / 'Android/Sdk/platform-tools/adb.exe'

def score(directory):
    run = json.loads((directory / 'run.json').read_text())
    capture = json.loads((directory / 'capture.json').read_text())
    pcm = np.fromfile(directory / 'final-pcm-f32be.raw', dtype='>f4').reshape(-1, 2)
    with wave.open(str(directory / 'final.wav'), 'wb') as wav:
        wav.setparams((2, 2, 48000, 0, 'NONE', 'not compressed'))
        wav.writeframes((np.clip(pcm, -1, 1) * 32767).astype('<i2').tobytes())
    release_target = run['target'] - run['preRoll']
    result = dict(run, capture=capture,
        releaseErrorBracketMs=[(run[k] - release_target) / 48 for k in ('releaseOutgoingBefore', 'releaseOutgoingAfter')],
        independentMusicalReference=False, pcmValid=False)
    integrity = not run['failure'] and not capture['overflow'] and len(pcm) == capture['frames'] and np.isfinite(pcm).all() and len(pcm) > 48000
    result['harnessIntegrity'] = bool(integrity)
    result['classification'] = 'harness-failure' if not integrity else 'diagnostic-finding'
    if not integrity:
        return dict(result, pcmValid=False, meetsInvestigationTarget=False,
                    invalidReason='harness integrity failed: metadata length/nonfinite/overflow/failure')
    if directory.name.startswith('real-'):
        references = []
        for source in sorted(directory.glob('source-*-f32be.raw')):
            signal = np.fromfile(source, dtype='>f4').reshape(-1, 2).mean(axis=1)
            count = len(signal) // 480
            rms = np.sqrt(np.mean(signal[:count * 480].reshape(count, 480) ** 2, axis=1))
            novelty = np.maximum(0, np.diff(rms, prepend=0))
            candidates = []
            for i in np.argsort(novelty)[::-1]:
                frame = int(i) * 480
                if all(abs(frame - old['frame']) > 4800 for old in candidates):
                    candidates.append({'frame': frame, 'energyRise': float(novelty[i]), 'uncertaintyFrames': 960})
                    if len(candidates) == 100: break
            references.append({'source': source.name, 'decodedFrames': len(signal),
                'provenance': 'Independent RMS energy-rise scan of copied decoded waveform; no production detector/grid input',
                'limitation': 'Onset candidates are not verified beats/downbeats/phrases; MP3 decoder delay retained',
                'onsetCandidates': sorted(candidates, key=lambda c: c['frame'])})
        return dict(result, invalidReason='No independently annotated beat/bar/phrase reference; musical accuracy unverified',
                    meetsInvestigationTarget=False, independentWaveformReferences=references,
                    referenceProvenance='preserved sidecar is scheduler input, not independent truth')
    if len(pcm) == 0 or capture['first'][1] < 0:
        return dict(result, invalidReason='empty capture / no incoming consumption',
            classification='playback-failure-missing-consumption' if integrity else 'harness-failure',
            meetsInvestigationTarget=False)
    mono = pcm.mean(axis=1)
    spectrum = np.fft.rfft(mono)
    frequencies = np.fft.rfftfreq(len(mono), 1 / 48000)
    spectrum[(frequencies < 2600) | (frequencies > 3400)] = 0
    carrier = np.fft.irfft(spectrum, n=len(mono))
    power = np.convolve(carrier * carrier, np.ones(96) / 96, mode='same')
    # Absolute truth at planned outgoing start; never fit away release/initial error.
    reference_start = capture['first'][0] - capture['start'] + run['target']
    tempo = run['analysis'][0]['bpm'] / run['analysis'][1]['bpm']
    if abs(tempo - 1) < .001:
        tempo = 1.0
    first_incoming = capture['first'][1] - capture['start'] + 11123 / tempo
    observed, errors, amplitudes = [], [], []
    ambiguous = False
    # Beat zero sits at zero envelope gain and may be physically unobservable. Score a full
    # 16-bar span from beat 4 through 68, retaining the absolute planned origin (no fitting).
    for beat in range(4, 69):
        # Locate each labelled burst using first-consumption provenance, not nearest planned beat.
        approximate = first_incoming + beat * 48000 * 60 / run['incomingBpm'] / tempo
        # Track observed bursts to avoid a search-window boundary imposing an artificial drift
        # ceiling. This changes marker search only; expected times/error origin stay absolute.
        if observed:
            approximate = observed[-1] + 48000 * 60 / run['incomingBpm'] / tempo + 240 / tempo
        radius = 4000 if observed else 8000
        lo = max(0, int(approximate - radius))
        hi = min(len(power), int(approximate + radius))
        if hi <= lo:
            break
        index = lo + int(np.argmax(power[lo:hi]))
        if index - lo < 96 or hi - index < 96:
            ambiguous = True
        amplitude = float(power[index])
        if amplitude < 1e-10:
            break
        competitors = power[lo:hi].copy()
        competitors[max(0, index - lo - 600):min(hi - lo, index - lo + 600)] = 0
        if np.max(competitors) >= amplitude * .95:
            ambiguous = True
        # Symmetric 10ms Hann burst peaks 240 source frames after its labelled start.
        onset = index - 240 / tempo
        observed.append(onset)
        amplitudes.append(amplitude)
        expected = reference_start + beat * 48000 * 60 / 176
        errors.append((onset - expected) / 48)
    reasons = []
    if run['failure']: reasons.append(run['failure'])
    if capture['overflow']: reasons.append('capture overflow')
    if run['underruns']: reasons.append('underrun')
    if len(errors) != 65: reasons.append(f'missing markers: {len(errors)}/65')
    if ambiguous: reasons.append('marker at search boundary / ambiguous')
    if np.max(np.abs(pcm)) >= .9999: reasons.append('clipped')
    if not integrity: reasons.append('harness integrity failed: metadata length/nonfinite/overflow/failure')
    result.update(pcmValid=not reasons, invalidReason='; '.join(reasons) or None,
        markerCount=len(errors), markerFrames=observed, markerPower=amplitudes,
        scoredBeatIndices=[4, 68],
        beatErrorsMs=errors, firstBeatErrorMs=errors[0] if errors else None,
        drift16BarsMs=errors[-1] - errors[0] if len(errors) == 65 else None,
        maxAbsoluteBeatErrorMs=max(map(abs, errors)) if errors else None,
        method='band-isolated known 3kHz burst peak minus 240 source frames; search by consumption provenance; no error fitting',
        measurementUncertaintyMs=2.0,
        meetsInvestigationTarget=not reasons and max(map(abs, errors)) <= 20 and abs(errors[-1] - errors[0]) <= 10)
    result['classification'] = ('timing-pass' if result['meetsInvestigationTarget'] else
        'timing-failure' if result['pcmValid'] else 'degraded-playback-finding') if integrity else 'harness-failure'
    result['firstConsumptionDelayFromReleaseMs'] = (capture['first'][1] - run.get('releaseMasterBefore', capture['first'][1])) / 48
    if integrity and result['firstConsumptionDelayFromReleaseMs'] > 1000:
        result['classification'] = 'playback-failure-delayed-consumption'
        result['invalidReason'] = 'Healthy bounded final-output recording; incoming consumption delayed; full 16-bar incoming alignment unavailable'
    result['detectorErrors'] = [
        {'bpmError': a['bpm'] - truth_bpm, 'anchorErrorMs': (a['anchor'] - pickup) / 48,
         'intervalErrorFrames': a['interval'] - 48000 * 60 / truth_bpm,
         'reference': 'generated absolute rational beat truth, not production detector'}
        for a, truth_bpm, pickup in zip(run['analysis'], (176, run['incomingBpm']), (7123, 11123))]
    return result

def validate_stretch_control(directory):
    """Independent per-channel 1ms RMS burst-onset estimator; no FFT or predicted windows."""
    pcm = np.fromfile(directory / 'final-pcm-f32be.raw', dtype='>f4').reshape(-1, 2)
    metadata = json.loads((directory / 'capture.json').read_text())
    healthy = len(pcm) == metadata['frames'] and len(pcm) > 0 and metadata['overflow'] == 0 and np.isfinite(pcm).all() and np.max(np.abs(pcm)) < .9999
    if not healthy:
        result = dict(valid=False, harnessIntegrity=False, reason='poisoned control capture metadata/PCM')
        (directory / 'validation.json').write_text(json.dumps(result))
        return result
    channels = []
    for channel in range(2):
        signal = pcm[:, channel]
        bins = len(signal) // 48
        rms = np.sqrt(np.mean(signal[:bins * 48].reshape(bins, 48) ** 2, axis=1))
        active = rms > .03
        starts = np.flatnonzero(active & ~np.r_[False, active[:-1]]) * 48
        # Merge holes within a burst; fixed 100ms exclusion is far below either beat period.
        peaks = []
        for frame in starts:
            if not peaks or frame - peaks[-1] > 4800: peaks.append(int(frame))
        intervals = np.diff(peaks)
        channels.append(dict(markers=len(peaks), medianSpacingFrames=float(np.median(intervals)) if len(intervals) else None,
            measuredBpm=float(2880000 / np.median(intervals)) if len(intervals) else None, firstOnsets=peaks[:8],
            drift16BarsMs=float((peaks[68] - peaks[4] - 64 * 2880000 / 176) / 48) if len(peaks) > 68 else None))
    result = dict(method='independent per-channel raw RMS threshold onsets, 1ms bins, no FFT/grid/predicted marker windows',
        uncertaintyMs=2, control=json.loads((directory / 'control.json').read_text()), channels=channels,
        stereoMaxDifference=float(np.max(np.abs(pcm[:, 0] - pcm[:, 1]))))
    result['valid'] = result['control']['underruns'] == 0 and all(c['markers'] >= 69 for c in channels)
    result['harnessIntegrity'] = True
    (directory / 'validation.json').write_text(json.dumps(result, indent=2))
    print(directory, result)
    return result

def main():
    p = argparse.ArgumentParser()
    p.add_argument('--out', required=True)
    p.add_argument('--serial', default='RFCY71NTX8Y')
    p.add_argument('--run-id', required=True)
    p.add_argument('--desktop-exit', type=int, default=0)
    a = p.parse_args()
    out = Path(a.out).resolve()
    manifest = json.loads((out / 'manifest.json').read_text())
    assert manifest['runId'] == a.run_id and manifest['serial'] == a.serial
    manifest['desktopExit'] = None if manifest['partial'] else a.desktop_exit
    shutil.copyfile(ROOT / f'platformAudio/build/diagnostic-real/inputs-{a.run_id}.json', out / 'inputs.json')
    desktop = out / 'desktop'
    if (ROOT / 'platformAudio/build/diagnostics' / a.run_id).exists():
        shutil.copytree(ROOT / 'platformAudio/build/diagnostics' / a.run_id, desktop)
    adb = [str(ADB), '-s', a.serial]
    remote = f'files/diagnostics/{a.run_id}'
    listing = subprocess.check_output(adb + ['shell', 'run-as', 'com.ocbpautomixer.audio.test', 'find', remote, '-type', 'f']).decode().splitlines()
    for name in listing:
        dest = out / 'android' / name.removeprefix(remote + '/')
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(subprocess.check_output(adb + ['exec-out', 'run-as', 'com.ocbpautomixer.audio.test', 'cat', name]))
    results = {}
    for target in ('desktop', 'android'):
        for directory in sorted((out / target).iterdir()) if (out / target).exists() else []:
            if directory.is_dir() and (directory / 'control.json').exists():
                validate_stretch_control(directory)
            if directory.is_dir() and (directory / 'run.json').exists():
                result = score(directory)
                (directory / 'metrics.json').write_text(json.dumps(result, indent=2))
                results[target + '/' + directory.name] = result
                print(target, directory.name, 'release', result['releaseErrorBracketMs'],
                      'PCM', result.get('firstBeatErrorMs'), 'drift', result.get('drift16BarsMs'),
                      'valid', result['pcmValid'], result.get('invalidReason'))
    (out / 'metrics.json').write_text(json.dumps(results, indent=2))
    manifest['missing'] = {t: [c for c in cases if not (out / t / c / 'identity.json').exists()] for t, cases in manifest['expected'].items()}
    manifest['complete'] = not manifest['partial'] and not any(manifest['missing'].values()) and manifest['androidExit'] == 0 and manifest['desktopExit'] == 0
    (out / 'manifest.json').write_text(json.dumps(manifest, indent=2))
    if any(not r.get('harnessIntegrity', False) for r in results.values()):
        raise SystemExit('Harness integrity failure; artifacts retained')

if __name__ == '__main__': main()
