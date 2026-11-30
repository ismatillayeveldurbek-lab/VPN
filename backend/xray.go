package main

import (
	"context"
	"strings"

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

// AddKey adds a VLESS key named email (idempotent).
func (x *Xray) AddKey(ctx context.Context, email, uuid string) error {
	_, err := x.client.AlterInbound(ctx, &handler.AlterInboundRequest{
		Tag: x.inbound,
		Operation: serial.ToTypedMessage(&handler.AddUserOperation{User: &protocol.User{
			Email:   email,
			Account: serial.ToTypedMessage(&vless.Account{Id: uuid, Flow: x.flow, Encryption: "none"}),
		}}),
	})
	if err != nil && strings.Contains(err.Error(), "already exists") {
		return nil
	}
	return err
}

// RemoveKey removes the key named email (idempotent).
func (x *Xray) RemoveKey(ctx context.Context, email string) error {
	_, err := x.client.AlterInbound(ctx, &handler.AlterInboundRequest{
		Tag:       x.inbound,
		Operation: serial.ToTypedMessage(&handler.RemoveUserOperation{Email: email}),
	})
	if err != nil && (strings.Contains(err.Error(), "not found") || strings.Contains(err.Error(), "not exist")) {
		return nil
	}
	return err
}

// Emails lists the named keys Xray currently holds on the inbound.
func (x *Xray) Emails(ctx context.Context) (map[string]bool, error) {
	resp, err := x.client.GetInboundUsers(ctx, &handler.GetInboundUserRequest{Tag: x.inbound})
	if err != nil {
		return nil, err
	}
	out := map[string]bool{}
	for _, u := range resp.Users {
		if u.Email != "" {
			out[u.Email] = true
		}
	}
	return out, nil
}
