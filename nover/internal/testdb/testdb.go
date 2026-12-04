// Package testdb gives tests a fresh, migrated PostgreSQL database.
//
// Tests that need it are skipped unless NOVER_TEST_DATABASE_URL points at a
// server where the role may create databases, e.g.
// postgres://nover:nover-dev@127.0.0.1:5432/nover_test.
package testdb

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"net/url"
	"os"
	"testing"

	"github.com/jackc/pgx/v5"

	"github.com/noname0101-main/Claude-Code/nover/internal/store"
)

// New creates a database for this test, migrates it and drops it at cleanup.
func New(t testing.TB) (*store.Store, string) {
	t.Helper()
	base := os.Getenv("NOVER_TEST_DATABASE_URL")
	if base == "" {
		t.Skip("NOVER_TEST_DATABASE_URL not set")
	}
	ctx := context.Background()
	admin, err := pgx.Connect(ctx, base)
	if err != nil {
		t.Fatal(err)
	}
	defer admin.Close(ctx)
	var b [6]byte
	_, _ = rand.Read(b[:])
	name := "nover_t_" + hex.EncodeToString(b[:])
	if _, err := admin.Exec(ctx, "CREATE DATABASE "+name); err != nil {
		t.Fatal(err)
	}
	u, err := url.Parse(base)
	if err != nil {
		t.Fatal(err)
	}
	u.Path = "/" + name
	st, err := store.Open(ctx, u.String())
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		st.Close()
		c, err := pgx.Connect(context.Background(), base)
		if err == nil {
			_, _ = c.Exec(context.Background(), "DROP DATABASE IF EXISTS "+name+" WITH (FORCE)")
			c.Close(context.Background())
		}
	})
	if _, err := st.Migrate(ctx); err != nil {
		t.Fatal(err)
	}
	return st, u.String()
}
