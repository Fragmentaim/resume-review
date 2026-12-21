package resume

import (
	"bufio"
	"errors"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"testing"

	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/Fragmentaim/resume-review/internal/testdb"
	"github.com/google/uuid"
	"gorm.io/gorm"
)

func TestManageDocuments(t *testing.T) {
	ctx := t.Context()
	db := testdb.Open(t)
	check := func(err error) {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
	}
	owner := postgres.User{ID: uuid.NewString(), Email: "owner@example.test", Role: "user"}
	check(db.Create(&owner).Error)
	store, err := render.New(t.TempDir(), "")
	check(err)
	dir, err := os.MkdirTemp("/tmp", "jp-")
	check(err)
	t.Cleanup(func() { os.RemoveAll(dir) })
	t.Setenv("TEAM_BRIDGE_DIR", dir)
	t.Setenv("MODEL_API_KEY", "local")
	s := New(db)
	check(s.ConfigureTeams(ctx, store, nil))
	asset := func() render.Asset {
		a := render.Asset{ID: uuid.NewString(), Pages: []render.Page{{No: 1}}}
		check(os.Mkdir(store.Path(a.ID), 0700))
		return a
	}
	doc, err := s.CreateUpload(ctx, owner.ID, "原名", asset())
	check(err)
	v1, err := s.OwnedVersion(ctx, owner.ID, doc.CurrentVersionID)
	check(err)
	if !IsInvalid(s.Delete(ctx, owner.ID, "", v1.ID)) {
		t.Fatal("removed last version")
	}
	check(s.RenameDocument(ctx, owner.ID, doc.ID, "新名称"))
	v2, err := s.AddVersion(ctx, v1, asset())
	check(err)
	v3, err := s.AddVersion(ctx, v2, asset())
	check(err)
	for _, err := range []error{s.Delete(ctx, uuid.NewString(), doc.ID, ""), s.Delete(ctx, uuid.NewString(), "", v2.ID), s.RenameDocument(ctx, uuid.NewString(), doc.ID, "其他")} {
		if !errors.Is(err, gorm.ErrRecordNotFound) {
			t.Fatal("owner check", err)
		}
	}
	check(s.SelectVersion(ctx, v2))
	team := s.TeamFor(v2)
	matched := true
	_, err = team.match(ctx, "测试岗位", []requirement{{Requirement: "Go", Matched: &matched, Reason: "有项目"}})
	check(err)
	check(db.Create(&annotation{ID: uuid.NewString(), VersionID: v2.ID, AgentID: "editor", BlockIDs: []string{"P1-B01"}, Problem: "核实原文"}).Error)
	check(os.Mkdir(team.dir, 0700))
	socket, err := net.Listen("unix", filepath.Join(s.teams.root, "launch.sock"))
	check(err)
	defer socket.Close()
	received := make(chan string, 1)
	go func() {
		conn, err := socket.Accept()
		if err != nil {
			received <- err.Error()
			return
		}
		defer conn.Close()
		command, err := bufio.NewReader(conn).ReadString('\n')
		if err != nil {
			received <- err.Error()
			return
		}
		received <- command
		fmt.Fprintln(conn, "ready")
	}()
	check(s.Delete(ctx, owner.ID, "", v2.ID))
	if cmd := <-received; cmd != "purge "+v2.ID+"\n" {
		t.Fatal(cmd)
	}
	if !team.deleted {
		t.Fatal("team still active")
	}
	d, err := s.Document(ctx, owner.ID, doc.ID)
	check(err)
	child, err := s.OwnedVersion(ctx, owner.ID, v3.ID)
	check(err)
	if d.Title != "新名称" || d.CurrentVersionID != v1.ID || *child.ParentVersionID != v1.ID {
		t.Fatal(d, child)
	}
	if _, err = os.Stat(store.Path(v2.StorageKey)); !os.IsNotExist(err) {
		t.Fatal("asset retained")
	}
	check(s.Delete(ctx, owner.ID, "", v1.ID))
	d, err = s.Document(ctx, owner.ID, doc.ID)
	check(err)
	if d.CurrentVersionID != v3.ID {
		t.Fatal(d)
	}
	check(s.Delete(ctx, owner.ID, doc.ID, ""))
	list, err := s.List(ctx, owner.ID)
	check(err)
	if len(list) != 0 {
		t.Fatal(list)
	}
}
