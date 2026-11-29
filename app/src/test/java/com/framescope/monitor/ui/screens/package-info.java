// Robolectric installs Conscrypt by default; its JVM native library is not
// available on every developer machine. These tests do not need TLS.
@org.robolectric.annotation.ConscryptMode(org.robolectric.annotation.ConscryptMode.Mode.OFF)
package com.framescope.monitor.ui.screens;
