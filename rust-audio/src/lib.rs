pub mod bla_shield;
pub mod delay_buffer;
pub mod jni_bridge;

pub use delay_buffer::DualAudioDelay;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn test_engine_initialization() {
        let engine = DualAudioDelay::new();
        assert_eq!(engine.buffer_capacity_ms(), 600);
    }
}
