// Portions translated from the Muse Gadget SDK (linux/src/musegadget/noise/, commit 6a1630e),
// Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under the Apache License, Version 2.0.
// Modified for MuseDive for Android. See NOTICE and THIRD_PARTY_NOTICES.md.
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.muse

/** Failures of the Noise link: bad protobuf, protocol violations, a poisoned state, or an oversized payload. */
sealed class MuseNoiseException(message: String) : Exception(message) {
    class Proto(detail: String) : MuseNoiseException("Muse protobuf error: $detail")
    class Protocol(detail: String) : MuseNoiseException("Muse Noise error: $detail")
    class Poisoned : MuseNoiseException("Muse Noise state poisoned after prior failure")
    class PayloadTooLarge(val size: Int) : MuseNoiseException("Muse payload too large ($size bytes)")
}
