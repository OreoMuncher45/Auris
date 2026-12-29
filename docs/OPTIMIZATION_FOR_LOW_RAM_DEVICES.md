# Optimization Plan for Modest Cellphones (4-2GB RAM)

## Introduction
This plan outlines strategies to optimize the Auris application for devices with limited RAM (4-6GB), ensuring smooth performance on budget-friendly smartphones without compromising core functionality.

## Optimization Strategies

### 1. Memory Management
- **Reduce memory footprint**: Implement lazy loading for images and resources
- **Memory pooling**: Reuse objects instead of creating new ones frequently
- **Garbage collection tuning**: Adjust GC intervals to prevent memory spikes
- **Avoid leaks**: Ensure all listeners and callbacks are properly unregistered

### 2. UI Optimization
- **Simplified UI**: Reduce complex animations and transitions
- **Flat design**: Use simpler color schemes without gradients or heavy shadows
- **Reduced asset sizes**: Optimize images and sounds to smaller file sizes
- **Font optimization**: Use system fonts instead of custom webfonts

### 3. Performance Improvements
- **Background process management**: Limit non-essential background operations
- **Frame rate targeting**: Aim for 30fps on lower-end devices instead of 60fps
- **Async operations**: Move heavy computations to background threads
- **Buffer management**: Implement proper buffer recycling for media playback

### 4. Battery Optimization
- **Reduce wake locks**: Minimize time holding CPU wakelocks
- **Optimized sync intervals**: Increase intervals for non-critical data sync
- **Smart scheduling**: Schedule heavy tasks during charging periods

### 5. Network Considerations
- **Compressed responses**: Enable GZIP compression for all API responses
- **Efficient parsing**: Use efficient JSON parsers that minimize memory allocation
- **Offline-first approach**: Cache responses and reduce need for constant connectivity

## Implementation Checklist

- [ ] **Memory Optimization**
  - [ ] Implement object pooling for frequently created objects
  - [ ] Set appropriate heap size limits
  - [ ] Add memory leak detection and fixes
  - [ ] Test with Android Studio Profiler on 2GB device

- [ ] **UI Simplification**
  - [ ] Remove or simplify complex animations
  - [ ] Replace custom fonts with system alternatives
  - [ ] Optimize all images (WebP format, compressed sizes)
  - [ ] Reduce color palette complexity

- [ ] **Performance Tuning**
  - [ ] Implement background thread for music processing
  - [ ] Set target FPS ratio (30fps for low RAM, 60fps for higher)
  - [ ] Add adaptive quality settings based on device capability
  - [ ] Profile and optimize critical code paths

- [ ] **Battery Optimization**
  - [ ] Reduce wakelock usage
  - [ ] Implement intelligent sync scheduling
  - [ ] Add battery usage preferences in settings
  - [ ] Test battery drain on target devices

- [ ] **Network Efficiency**
  - [ ] Enable GZIP compression
  - [ ] Implement response caching
  - [ ] Add offline mode with stale-while-revalidate
  - [ ] Test on slow/unstable network connections

- [ ] **Testing & Validation**
  - [ ] Test on devices with 2GB, 3GB, 4GB RAM
  - [ ] Use Android Vitals to monitor ANR/crash rates
  - [ ] Profile memory usage across typical usage flows
  - [ ] Gather feedback from users with modest devices

## Summary

This optimization plan targets improved performance and usability of Auris on devices with 4-6GB RAM through strategic memory management, UI simplification, performance tuning, battery optimization, and network efficiency. The checklist provides concrete steps for implementation, and testing on actual modest devices is crucial for validation. Key benefits include smoother operation, reduced battery consumption, and broader device compatibility without sacrificing core music playback functionality.

The optimization should be iterative: implement, test on target devices, gather metrics, and refine based on real-world performance data. Prioritize changes that have the most significant impact on perceived performance for users with limited hardware resources.

### 6. Cache Management & Overflow Prevention (Crucial for Low-RAM Devices)
- **Bounded LRU Caches**: Enforce strict upper limits on audio, image, and metadata caches to prevent Out Of Memory (OOM) errors and disk/RAM overflow.
- **Dynamic Eviction Policy**: Implement aggressive cache eviction when device available memory drops below critical thresholds or storage free space is low.
- **Cache Compression**: Compress cached metadata and artwork thumbnails to minimize footprint.
- **Temporary File Cleanup**: Auto-purge stale temporary audio segments and incomplete downloads on startup and shutdown.

- [ ] **Cache Optimization & Overflow Prevention**
  - [ ] Implement strict maximum size limits for audio and image LRU caches
  - [ ] Add dynamic cache eviction based on low RAM/storage alerts
  - [ ] Compress image thumbnails and cache entries
  - [ ] Add routine cleanup of temporary files and incomplete chunks

### 7. Global Performance Mode Switcher (Eco / Balanced / Full Throttle)
- **Settings Toggle**: Introduce a global performance mode setting in `AppSettings` and `SettingsSheet` (matching the Automix performance mode UI style).
- **Options**:
  - **Eco (Econômico)**: Limits background sync, caps FPS at 30, restricts heavy analytical caching, and aggressively purges cache. Ideal for 2GB-3GB RAM devices.
  - **Balanced (Equilibrado)**: Default behavior with standard cache limits and moderate background tasks.
  - **Full Throttle (Força Total)**: Unrestricted cache limits, high performance threads, full 60fps animations. For high-end devices.

- [ ] **Global Performance Mode Button & Settings Integration**
  - [ ] Add global performance mode state to `AppSettings` (Eco, Balanced, Full Throttle)
  - [ ] Create UI picker in `SettingsSheet.kt` matching the Automix performance mode style
  - [ ] Wire mode selection to dynamically adjust cache limits, background refresh, and animation settings
