//go:build windows && (amd64 || arm64)

package wfp

// WithoutUserCondition leaves the permit's user condition out until the
// returned function is called, so a test can tell which condition failed.
func WithoutUserCondition() (restore func()) {
	old := permitUsers
	permitUsers = ""
	return func() { permitUsers = old }
}
