package main

import (
	"context"
	"fmt"
	"log"
	"strings"
	"time"

	handler "github.com/xtls/xray-core/app/proxyman/command"
	"github.com/xtls/xray-core/common/protocol"
	"github.com/xtls/xray-core/common/serial"
	"github.com/xtls/xray-core/proxy/vless"
	"google.golang.org/grpc"
	"google.golang.org/grpc/credentials/insecure"
)

// Xray adds and removes VLESS users on the running server through its gRPC API, so
// granting or revoking access never restarts Xray or drops other users' connections.
type Xray struct {
	client  handler.HandlerServiceClient
	conn    *grpc.ClientConn
	inbound string
	flow    string // "xtls-rprx-vision" for MODE=tcp, empty for xhttp
}

func dialXray(addr, inbound, flow string) (*Xray, error) {
	conn, err := grpc.NewClient(addr, grpc.WithTransportCredentials(insecure.NewCredentials()))
	if err != nil {
		return nil, err
	}
	return &Xray{client: handler.NewHandlerServiceClient(conn), conn: conn, inbound: inbound, flow: flow}, nil
}

func (x *Xray) Close() error { return x.conn.Close() }

// Users are identified in Xray by "u<id>@tulpor" so they can be removed without the UUID.
func xrayEmail(id int64) string { return fmt.Sprintf("u%d@tulpor", id) }

func (x *Xray) Add(ctx context.Context, u User) error {
	_, err := x.client.AlterInbound(ctx, &handler.AlterInboundRequest{
		Tag: x.inbound,
		Operation: serial.ToTypedMessage(&handler.AddUserOperation{User: &protocol.User{
			Email:   xrayEmail(u.ID),
			Account: serial.ToTypedMessage(&vless.Account{Id: u.UUID, Flow: x.flow, Encryption: "none"}),
		}}),
	})
	if err != nil && strings.Contains(err.Error(), "already exists") {
		return nil
	}
	return err
}

func (x *Xray) Remove(ctx context.Context, id int64) error {
	_, err := x.client.AlterInbound(ctx, &handler.AlterInboundRequest{
		Tag:       x.inbound,
		Operation: serial.ToTypedMessage(&handler.RemoveUserOperation{Email: xrayEmail(id)}),
	})
	if err != nil && (strings.Contains(err.Error(), "not found") || strings.Contains(err.Error(), "not exist")) {
		return nil
	}
	return err
}

// Apply makes Xray match the user's current state (active -> present, otherwise absent).
func (x *Xray) Apply(ctx context.Context, u User, now time.Time) error {
	if u.Active(now) {
		return x.Add(ctx, u)
	}
	return x.Remove(ctx, u.ID)
}

// Sync reconciles every user. Runs at start-up (Xray forgets API-added users when it
// restarts) and periodically, which is also what revokes access when a plan expires.
func (x *Xray) Sync(ctx context.Context, store *Store, now time.Time) error {
	users, err := store.Users("")
	if err != nil {
		return err
	}
	var firstErr error
	for _, u := range users {
		if err := x.Apply(ctx, u, now); err != nil && firstErr == nil {
			firstErr = err
		}
	}
	return firstErr
}

func (x *Xray) SyncLoop(ctx context.Context, store *Store, every time.Duration) {
	t := time.NewTicker(every)
	defer t.Stop()
	for {
		if err := x.Sync(ctx, store, time.Now()); err != nil {
			log.Printf("xray sync: %v", err)
		}
		select {
		case <-ctx.Done():
			return
		case <-t.C:
		}
	}
}
