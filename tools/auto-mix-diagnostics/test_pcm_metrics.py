"""Exercise the actual off-thread PCM scorer against independent generated cases."""
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
import numpy as np

spec = importlib.util.spec_from_file_location('collect_diagnostic', Path(__file__).with_name('collect.py'))
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)

class PcmMetricsTest(unittest.TestCase):
    def test_independent_stereo_spacing_control(self):
        for bpm in (170, 176):
            with self.subTest(bpm=bpm), tempfile.TemporaryDirectory(dir=r'C:\Users\steve\AppData\Local\Temp\opencode') as tmp:
                directory = Path(tmp)
                pcm = np.zeros((1400000, 2), dtype=np.float32)
                j = np.arange(480)
                burst = .4 * np.sin(np.pi * j / 480) * np.sin(2 * np.pi * 3000 * j / 48000)
                for beat in range(75):
                    start = 11123 + round(beat * 2880000 / bpm)
                    pcm[start:start + 480] += burst[:, None]
                pcm.astype('>f4').tofile(directory / 'final-pcm-f32be.raw')
                (directory / 'control.json').write_text(json.dumps(dict(underruns=0)))
                (directory / 'capture.json').write_text(json.dumps(dict(frames=len(pcm), overflow=0)))
                result = module.validate_stretch_control(directory)
                self.assertTrue(result['valid'])
                self.assertEqual(0, result['stereoMaxDifference'])
                self.assertAlmostEqual(bpm, result['channels'][0]['measuredBpm'], delta=.1)
                expected_drift = 64 * (2880000 / bpm - 2880000 / 176) / 48
                self.assertAlmostEqual(expected_drift, result['channels'][0]['drift16BarsMs'], delta=2)

    def run_signal(self, shift=0, drift=0, silent=False, clipped=False, truncated=False, ambiguous=False, poison=None):
        with tempfile.TemporaryDirectory(dir=r'C:\Users\steve\AppData\Local\Temp\opencode') as tmp:
            directory = Path(tmp)
            target = 50000
            pcm = np.zeros((1_250_000, 2), dtype=np.float32)
            j = np.arange(480)
            burst = .4 * np.sin(np.pi * j / 480) * np.sin(2 * np.pi * 3000 * j / 48000)
            if not silent:
                for beat in range(70):
                    frame = target + round(beat * 48000 * 60 / 176) + shift + beat * drift
                    pcm[frame:frame + 480] += burst[:, None]
                    if ambiguous:
                        pcm[frame + 2000:frame + 2480] += burst[:, None]
            if clipped: pcm[100, :] = 1.0
            if truncated: pcm = pcm[:400000]
            if poison == 'nonfinite': pcm[100, :] = np.nan
            pcm.astype('>f4').tofile(directory / 'final-pcm-f32be.raw')
            (directory / 'run.json').write_text(json.dumps(dict(target=target, preRoll=11123,
                incomingBpm=176, detected=False, failure=None, underruns=0,
                releaseOutgoingBefore=target - 11123 + shift, releaseOutgoingAfter=target - 11123 + shift,
                analysis=[dict(bpm=176, anchor=7123, interval=16364), dict(bpm=176, anchor=11123, interval=16364)])))
            (directory / 'capture.json').write_text(json.dumps(dict(frames=len(pcm), overflow=0,
                start=0, first=[0, target - 11123 + shift], positions=[0, 0])))
            if poison in ('length', 'overflow'):
                path = directory / 'capture.json'
                meta = json.loads(path.read_text())
                meta['frames' if poison == 'length' else 'overflow'] += 1
                path.write_text(json.dumps(meta))
            return module.score(directory)

    def test_poisoned_metadata_never_passes(self):
        for poison in ('length', 'overflow', 'nonfinite'):
            result = self.run_signal(poison=poison)
            self.assertFalse(result['harnessIntegrity'])
            self.assertFalse(result['pcmValid'])
            self.assertFalse(result['meetsInvestigationTarget'])

    def test_poisoned_control_rejected(self):
        with tempfile.TemporaryDirectory(dir=r'C:\Users\steve\AppData\Local\Temp\opencode') as tmp:
            d = Path(tmp)
            np.zeros((1000, 2), dtype='>f4').tofile(d / 'final-pcm-f32be.raw')
            (d / 'capture.json').write_text(json.dumps(dict(frames=1001, overflow=0)))
            result = module.validate_stretch_control(d)
            self.assertFalse(result['valid'])
            self.assertFalse(result['harnessIntegrity'])

    def test_shift_is_retained(self):
        score = self.run_signal(shift=1440)
        self.assertTrue(score['pcmValid'])
        self.assertAlmostEqual(30, score['firstBeatErrorMs'], delta=.1)
        self.assertFalse(score['meetsInvestigationTarget'])

    def test_drift_uses_full_16_bars(self):
        score = self.run_signal(drift=12)
        self.assertTrue(score['pcmValid'])
        self.assertAlmostEqual(16, score['drift16BarsMs'], delta=.1)
        self.assertFalse(score['meetsInvestigationTarget'])

    def test_clean_signal_passes(self):
        self.assertTrue(self.run_signal()['meetsInvestigationTarget'])

    def test_silent_clipped_truncated_and_ambiguous_never_pass(self):
        for kwargs in (dict(silent=True), dict(clipped=True), dict(truncated=True), dict(ambiguous=True)):
            with self.subTest(**kwargs):
                score = self.run_signal(**kwargs)
                self.assertFalse(score['pcmValid'])
                self.assertFalse(score['meetsInvestigationTarget'])

if __name__ == '__main__': unittest.main()
