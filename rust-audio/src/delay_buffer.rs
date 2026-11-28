//! A pre-allocated circular delay buffer for interleaved 48 kHz stereo PCM.
//!
//! Positive delays delay output 2; negative delays delay output 1. At zero
//! delay, both outputs receive the input without a delay.

/// Audio sample rate, in frames per second.
pub const SAMPLE_RATE_HZ: usize = 48_000;
/// Number of interleaved samples in one stereo frame.
pub const CHANNELS: usize = 2;
/// Circular-buffer capacity: 600 ms at 48 kHz.
pub const DELAY_BUFFER_FRAMES: usize = 28_800;
/// Maximum delay in either direction, in milliseconds.
pub const MAX_DELAY_MS: i32 = 500;

const FRAMES_PER_MS: usize = SAMPLE_RATE_HZ / 1_000;
const SOFT_CLIP_KNEE: f32 = 0.90;

type StereoFrame = [i16; CHANNELS];

/// A stereo PCM delay line with independently volume-controlled outputs.
///
/// The delay buffer is allocated by [`DualAudioDelay::new`] and is not
/// reallocated while processing. `process` handles complete stereo frames in
/// the common prefix of its three slices; any incomplete trailing sample or
/// unmatched tail is left untouched.
pub struct DualAudioDelay {
    buffer: Vec<StereoFrame>,
    write_index: usize,
    /// Number of valid prior frames, capped at the buffer capacity.
    frames_written: usize,
    delay_frames: usize,
    delay_output_1: bool,
    volume_1: f32,
    volume_2: f32,
}

impl DualAudioDelay {
    /// Creates a delay line with zero delay and unity volume on both outputs.
    pub fn new() -> Self {
        Self {
            buffer: vec![[0; CHANNELS]; DELAY_BUFFER_FRAMES],
            write_index: 0,
            frames_written: 0,
            delay_frames: 0,
            delay_output_1: false,
            volume_1: 1.0,
            volume_2: 1.0,
        }
    }

    /// Returns the buffer capacity in milliseconds.
    pub fn buffer_capacity_ms(&self) -> usize {
        DELAY_BUFFER_FRAMES * 1_000 / SAMPLE_RATE_HZ
    }

    /// Sets the delay offset in milliseconds.
    ///
    /// The value is clamped to `-500..=500`. A negative value delays output 1;
    /// a positive value delays output 2. Zero sends the current input frame to
    /// both outputs.
    pub fn set_delay_ms(&mut self, offset_ms: i32) {
        let offset_ms = offset_ms.clamp(-MAX_DELAY_MS, MAX_DELAY_MS);
        self.delay_output_1 = offset_ms < 0;
        self.delay_frames = offset_ms.unsigned_abs() as usize * FRAMES_PER_MS;
    }

    /// Sets the output gains.
    ///
    /// Gains are non-negative and may exceed 1.0. NaN and negative values are
    /// treated as silence; positive infinity is accepted and soft-clipped.
    /// Over-unity signals are soft-clipped before conversion to `i16`.
    pub fn set_volumes(&mut self, vol1: f32, vol2: f32) {
        self.volume_1 = sanitize_gain(vol1);
        self.volume_2 = sanitize_gain(vol2);
    }

    /// Processes interleaved stereo PCM without allocating.
    ///
    /// Only complete frames in the common prefix of `input`, `out1`, and
    /// `out2` are processed. For example, a 5-sample input contains two
    /// complete frames; its final sample is ignored.
    pub fn process(&mut self, input: &[i16], out1: &mut [i16], out2: &mut [i16]) {
        let frame_count = (input.len() / CHANNELS)
            .min(out1.len() / CHANNELS)
            .min(out2.len() / CHANNELS);

        for frame_index in 0..frame_count {
            let sample_index = frame_index * CHANNELS;
            let input_frame = [input[sample_index], input[sample_index + 1]];

            // Save the current frame before advancing the circular buffer.
            self.buffer[self.write_index] = input_frame;

            let delayed_frame = if self.delay_frames == 0 {
                input_frame
            } else if self.frames_written < self.delay_frames {
                [0; CHANNELS]
            } else {
                let read_index = if self.write_index >= self.delay_frames {
                    self.write_index - self.delay_frames
                } else {
                    self.write_index + DELAY_BUFFER_FRAMES - self.delay_frames
                };
                self.buffer[read_index]
            };

            let frame_1 = if self.delay_output_1 {
                delayed_frame
            } else {
                input_frame
            };
            let frame_2 = if self.delay_output_1 {
                input_frame
            } else {
                delayed_frame
            };

            out1[sample_index] = apply_gain(frame_1[0], self.volume_1);
            out1[sample_index + 1] = apply_gain(frame_1[1], self.volume_1);
            out2[sample_index] = apply_gain(frame_2[0], self.volume_2);
            out2[sample_index + 1] = apply_gain(frame_2[1], self.volume_2);

            self.write_index += 1;
            if self.write_index == DELAY_BUFFER_FRAMES {
                self.write_index = 0;
            }
            self.frames_written = (self.frames_written + 1).min(DELAY_BUFFER_FRAMES);
        }
    }
}

impl Default for DualAudioDelay {
    fn default() -> Self {
        Self::new()
    }
}

fn sanitize_gain(gain: f32) -> f32 {
    if gain.is_nan() || gain <= 0.0 {
        0.0
    } else {
        gain
    }
}

fn apply_gain(sample: i16, gain: f32) -> i16 {
    if gain == 0.0 || sample == 0 {
        return 0;
    }

    // Preserve exact PCM values at unity gain, including i16::MIN.
    if gain == 1.0 {
        return sample;
    }

    let scaled = sample as f32 * gain;
    if scaled.is_nan() {
        return 0;
    }

    // Keep ordinary signals linear, then smoothly approach the representable
    // limit for over-unity signals. Separate limits account for i16's
    // asymmetric positive and negative ranges.
    let limit = if scaled.is_sign_negative() {
        32_768.0
    } else {
        32_767.0
    };
    let magnitude = scaled.abs();
    let knee = limit * SOFT_CLIP_KNEE;

    let clipped_magnitude = if magnitude <= knee {
        magnitude
    } else {
        let width = limit - knee;
        knee + width * ((magnitude - knee) / width).tanh()
    };

    let clipped = if scaled.is_sign_negative() {
        -clipped_magnitude
    } else {
        clipped_magnitude
    };

    clipped
        .round()
        .clamp(i16::MIN as f32, i16::MAX as f32) as i16
}

#[cfg(test)]
mod tests {
    use super::*;

    fn process_frames(
        delay: &mut DualAudioDelay,
        input: &[i16],
    ) -> (Vec<i16>, Vec<i16>) {
        let mut out1 = vec![i16::MIN; input.len()];
        let mut out2 = vec![i16::MIN; input.len()];
        delay.process(input, &mut out1, &mut out2);
        (out1, out2)
    }

    #[test]
    fn constants_describe_expected_capacity() {
        assert_eq!(SAMPLE_RATE_HZ, 48_000);
        assert_eq!(DELAY_BUFFER_FRAMES, 28_800);
        assert_eq!(DELAY_BUFFER_FRAMES * 1_000 / SAMPLE_RATE_HZ, 600);
    }

    #[test]
    fn default_is_zero_delay_and_unity_volume() {
        let mut delay = DualAudioDelay::new();
        let input = [100, -200, 30_000, -32_768];
        let (out1, out2) = process_frames(&mut delay, &input);
        assert_eq!(out1, input);
        assert_eq!(out2, input);
    }

    #[test]
    fn positive_delay_delays_only_output_two() {
        let mut delay = DualAudioDelay::new();
        delay.set_delay_ms(1);

        // 1 ms is 48 frames. Give each frame distinct channel values.
        let input: Vec<i16> = (0..50)
            .flat_map(|frame| [frame as i16 + 1, -(frame as i16) - 1])
            .collect();
        let (out1, out2) = process_frames(&mut delay, &input);

        assert_eq!(out1, input);
        assert!(out2[..48 * CHANNELS].iter().all(|&sample| sample == 0));
        assert_eq!(
            &out2[48 * CHANNELS..],
            &input[..2 * CHANNELS]
        );
    }

    #[test]
    fn negative_delay_delays_only_output_one() {
        let mut delay = DualAudioDelay::new();
        delay.set_delay_ms(-1);

        let input: Vec<i16> = (0..50)
            .flat_map(|frame| [frame as i16 + 1, -(frame as i16) - 1])
            .collect();
        let (out1, out2) = process_frames(&mut delay, &input);

        assert_eq!(out2, input);
        assert!(out1[..48 * CHANNELS].iter().all(|&sample| sample == 0));
        assert_eq!(
            &out1[48 * CHANNELS..],
            &input[..2 * CHANNELS]
        );
    }

    #[test]
    fn zero_delay_passes_through_to_both_outputs_after_delay_change() {
        let mut delay = DualAudioDelay::new();
        delay.set_delay_ms(10);
        delay.set_delay_ms(0);

        let input = [1, 2, 3, 4];
        let (out1, out2) = process_frames(&mut delay, &input);
        assert_eq!(out1, input);
        assert_eq!(out2, input);
    }

    #[test]
    fn delay_is_clamped_to_five_hundred_milliseconds() {
        let mut delay = DualAudioDelay::new();
        delay.set_delay_ms(501);

        // 500 ms is 24_000 frames at 48 kHz.
        let frame_count = 24_002;
        let mut input = vec![0; frame_count * CHANNELS];
        input[0] = 12_345;
        input[1] = -12_345;
        let (out1, out2) = process_frames(&mut delay, &input);

        assert_eq!(&out1[..2], &input[..2]);
        assert_eq!(out2[24_000 * CHANNELS], 12_345);
        assert_eq!(out2[24_000 * CHANNELS + 1], -12_345);
    }

    #[test]
    fn delay_line_wraps_without_losing_recent_frames() {
        let mut delay = DualAudioDelay::new();
        delay.set_delay_ms(1);

        let frame_count = DELAY_BUFFER_FRAMES + 60;
        let input: Vec<i16> = (0..frame_count)
            .flat_map(|frame| {
                let value = (frame % 30_000) as i16;
                [value, -value]
            })
            .collect();
        let (out1, out2) = process_frames(&mut delay, &input);

        assert_eq!(out1, input);
        let delay_samples = 48 * CHANNELS;
        assert_eq!(
            &out2[delay_samples..],
            &input[..input.len() - delay_samples]
        );
    }

    #[test]
    fn volumes_are_applied_independently() {
        let mut delay = DualAudioDelay::new();
        delay.set_volumes(0.5, 0.25);

        let input = [1_000, -1_000, 20_000, -20_000];
        let (out1, out2) = process_frames(&mut delay, &input);

        assert_eq!(out1, [500, -500, 10_000, -10_000]);
        assert_eq!(out2, [250, -250, 5_000, -5_000]);
    }

    #[test]
    fn over_unity_gain_soft_clips_without_wrapping() {
        let mut delay = DualAudioDelay::new();
        delay.set_volumes(8.0, 8.0);

        let input = [i16::MAX, i16::MIN, 1_000, -1_000];
        let (out1, out2) = process_frames(&mut delay, &input);

        for sample in out1.iter().chain(out2.iter()) {
            assert!(*sample <= i16::MAX);
            assert!(*sample >= i16::MIN);
        }
        assert!(out1[0] > 0);
        assert!(out1[1] < 0);
        assert_eq!(out1, out2);
    }

    #[test]
    fn invalid_or_negative_volumes_are_silenced() {
        let mut delay = DualAudioDelay::new();
        delay.set_volumes(f32::NAN, -1.0);

        let (out1, out2) = process_frames(&mut delay, &[1_000, -1_000]);
        assert_eq!(out1, [0, 0]);
        assert_eq!(out2, [0, 0]);
    }

    #[test]
    fn positive_infinite_gain_is_safely_clipped() {
        let mut delay = DualAudioDelay::new();
        delay.set_volumes(f32::INFINITY, f32::INFINITY);

        let (out1, out2) = process_frames(&mut delay, &[1, -1]);
        assert!(out1[0] > 0);
        assert!(out1[1] < 0);
        assert_eq!(out1, out2);
    }

    #[test]
    fn incomplete_frames_and_unmatched_output_tails_are_untouched() {
        let mut delay = DualAudioDelay::new();
        let input = [10, 20, 30, 40, 50]; // Two complete frames.
        let mut out1 = [99; 7];
        let mut out2 = [88; 6];

        delay.process(&input, &mut out1, &mut out2);

        assert_eq!(out1, [10, 20, 30, 40, 99, 99, 99]);
        assert_eq!(out2, [10, 20, 30, 40, 88, 88]);
    }

    #[test]
    fn empty_slices_are_safe() {
        let mut delay = DualAudioDelay::new();
        delay.process(&[], &mut [], &mut []);
    }
}
