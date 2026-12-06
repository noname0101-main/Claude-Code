//go:build tools

// This file records golang.org/x/mobile/bind as a module dependency so that
// `gomobile bind ./mobile` (apps/android/scripts/build-engine.sh) can resolve
// it. It is excluded from normal builds by the "tools" build tag.
package mobile

import _ "golang.org/x/mobile/bind"
