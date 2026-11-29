// Robolectric installs Conscrypt by default. Its JVM native library ships for
// x86_64 only, so every sandbox test fails on an ARM developer machine before
// the test body runs. The app never uses Conscrypt from the UI tests; keep
// Robolectric on BouncyCastle for this package.
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
package com.framescope.monitor.ui;
