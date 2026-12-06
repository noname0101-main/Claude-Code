package api

import (
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/ratelimit"
)

type limiters struct {
	loginIP, loginEmail     *ratelimit.Limiter
	registerIP              *ratelimit.Limiter
	resetIP, resetEmail     *ratelimit.Limiter
	confirmIP, confirmEmail *ratelimit.Limiter
	verifyUser              *ratelimit.Limiter
	checkIP                 *ratelimit.Limiter
	deviceUser              *ratelimit.Limiter
	codeUser, codeIP        *ratelimit.Limiter
}

func newLimiters() *limiters {
	return &limiters{
		loginIP:      ratelimit.New(time.Minute, 20, 10),
		loginEmail:   ratelimit.New(15*time.Minute, 10, 5),
		registerIP:   ratelimit.New(time.Hour, 10, 5),
		resetIP:      ratelimit.New(time.Hour, 10, 5),
		resetEmail:   ratelimit.New(time.Hour, 3, 3),
		confirmIP:    ratelimit.New(time.Hour, 30, 10),
		confirmEmail: ratelimit.New(time.Hour, 10, 5),
		verifyUser:   ratelimit.New(time.Hour, 10, 5),
		checkIP:      ratelimit.New(time.Minute, 60, 20),
		deviceUser:   ratelimit.New(time.Hour, 30, 10),
		codeUser:     ratelimit.New(time.Hour, 10, 5),
		codeIP:       ratelimit.New(time.Hour, 30, 10),
	}
}
