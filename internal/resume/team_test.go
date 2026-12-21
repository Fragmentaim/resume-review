package resume

import (
	"bytes"
	"encoding/json"
	"errors"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/Fragmentaim/resume-review/internal/ocr"
	"github.com/Fragmentaim/resume-review/internal/postgres"
	"github.com/Fragmentaim/resume-review/internal/render"
	"github.com/Fragmentaim/resume-review/internal/testdb"
	"github.com/google/uuid"
	"gorm.io/gorm"
)

func TestTeamPermissions(t *testing.T) {
	team := Team{config: &teamRegistry{}, changed: make(chan struct{}), version: postgres.ResumeVersion{ID: uuid.NewString(), Pages: []postgres.ResumePage{{PageNo: 1, OCRStatus: "failed"}}}}
	for _, tc := range []struct{ role, tool, params, expected string }{
		{"designer", "write_draft", "{}", "没有此工具权限"},
		{"editor", "read_draft", "{}", "没有此工具权限"},
		{"designer", "submit_draft", "{}", "没有此工具权限"},
		{"editor", "submit_draft", "{}", "没有此工具权限"},
		{"designer", "show_job_match", "{}", "没有此工具权限"},
		{"advisor", "add_annotation", "{}", "没有此工具权限"},
		{"editor", "get_ocr_blocks", `{"version_id":"foreign"}`, "按工具定义"},

		{"editor", "show_job_match", `{"job_title":"Go","requirements":[{"requirement":"Go","reason":"缺少证据"}]}`, "是否满足"},
	} {
		t.Run(tc.role+"_"+tc.tool, func(t *testing.T) {
			data, err := json.Marshal(object{"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": object{"name": tc.tool, "arguments": json.RawMessage(tc.params)}})
			if err != nil {
				t.Fatal(err)
			}
			req := httptest.NewRequest("POST", "/mcp/"+tc.role, bytes.NewReader(data))
			req.SetPathValue("role", tc.role)
			w := httptest.NewRecorder()
			team.mcp(w, req)
			if !strings.Contains(w.Body.String(), tc.expected) {
				t.Fatal(w.Body.String())
			}
		})
	}
}

func TestVersionBinding(t *testing.T) {
	db := testdb.Open(t)
	ctx := t.Context()
	check := func(err error) {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
	}
	owner := postgres.User{ID: uuid.NewString(), Email: "test@example.test", Role: "user", Enabled: true}
	check(db.Create(&owner).Error)
	store, err := render.New(t.TempDir(), os.Getenv("CHROME_PATH"))
	check(err)
	docs := New(db)
	asset := func() render.Asset {
		return render.Asset{ID: uuid.NewString(), Pages: []render.Page{{No: 1, Width: 400, Height: 600}}}
	}
	doc, err := docs.CreateUpload(ctx, owner.ID, "后端", asset())
	check(err)
	v1, err := docs.OwnedVersion(ctx, owner.ID, doc.CurrentVersionID)
	check(err)
	_, err = docs.OwnedVersion(ctx, uuid.NewString(), v1.ID)
	if !errors.Is(err, gorm.ErrRecordNotFound) {
		t.Fatal("cross-owner version accessible", err)
	}
	blocks, err := (ocr.Fixture{}).Wait(ctx, "", 1)
	check(err)
	page := postgres.ResumePage{VersionID: v1.ID, PageNo: 1, OCRStatus: "succeeded", OCRBlocks: blocks.Blocks}
	check(db.Model(&page).Select("OCRStatus", "OCRBlocks").Updates(&page).Error)
	dir, err := os.MkdirTemp("/tmp", "jp-")
	check(err)
	t.Cleanup(func() { os.RemoveAll(dir) })
	t.Setenv("TEAM_BRIDGE_DIR", dir)
	t.Setenv("MODEL_API_KEY", "local")
	check(docs.ConfigureTeams(ctx, store, nil))
	team := docs.TeamFor(v1)
	if _, err := team.annotate(ctx, "editor", []string{"P1-B98"}, "未定位"); !IsInvalid(err) {
		t.Fatal(err)
	}
	if _, err := team.invoke(ctx, "editor", "get_ocr_blocks", json.RawMessage(`{"page_no":2}`)); !IsInvalid(err) {
		t.Fatal(err)
	}
	if _, err := team.Snapshot(ctx); err != nil {
		t.Fatal(err)
	}
	v2, err := docs.AddVersion(ctx, v1, asset())
	check(err)
	if team == docs.TeamFor(v2) || team != docs.TeamFor(v1) {
		t.Fatal("session followed a version switch")
	}
	_, err = team.annotate(ctx, "editor", []string{"P1-B01"}, "表达不清")
	check(err)
	marks, err := team.annotations(ctx)
	check(err)
	if len(marks) != 1 || marks[0].VersionID != v1.ID {
		t.Fatal(marks)
	}
	check(team.Ignore(ctx, marks[0].ID, true))
	check(docs.SelectVersion(ctx, v1))
	list, err := docs.List(ctx, owner.ID)
	check(err)
	if len(list) != 1 || list[0].VersionCount != 2 || list[0].CurrentVersionID != v1.ID {
		t.Fatal(list)
	}
	check(docs.SelectVersion(ctx, v2))
	check(db.Transaction(func(tx *gorm.DB) error {
		_, err := appendVersion(tx, v1, asset(), "ai")
		return err
	}))
	latest, err := docs.Document(ctx, owner.ID, doc.ID)
	check(err)
	if latest.CurrentVersionID != v2.ID {
		t.Fatal("late task overwrote selection")
	}
	exerciseDraft(t, team)
}

func exerciseDraft(t *testing.T, team *Team) {
	check := func(err error) {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
	}
	src := draftSource{HTML: "<p>Go</p>", CSS: "p { color: navy }"}
	check(team.resetSource(src))
	var err error
	if _, err = team.submit(); !IsInvalid(err) {
		t.Fatal("unreviewed draft accepted")
	}
	if os.Getenv("CHROME_PATH") == "" {
		return
	}
	_, err = team.render(t.Context(), "reviewer")
	check(err)
	src.HTML = "<p>Go 后端实习</p>"
	check(team.resetSource(src))
	if _, err = team.submit(); !IsInvalid(err) {
		t.Fatal("edited source submitted after review")
	}
	_, err = team.render(t.Context(), "designer")
	check(err)
	if _, err = team.submit(); !IsInvalid(err) {
		t.Fatal("newer render had no independent check")
	}
	_, err = team.render(t.Context(), "reviewer")
	check(err)
	_, err = team.submit()
	check(err)
	d, err := team.load()
	check(err)
	if _, err = team.Commit(t.Context(), d.Revision); !IsInvalid(err) {
		t.Fatal("user has not accepted yet")
	}
	check(team.resetSource(draftSource{HTML: "<p>unreviewed</p>"}))
	check(team.Decide(d.Revision, true))
	restored, err := team.workingSource()
	check(err)
	if restored != src {
		t.Fatal("accepted draft was changed after review")
	}
	manifest, err := os.ReadFile(team.path("current"))
	check(err)
	newVersion, err := team.Commit(t.Context(), d.Revision)
	check(err)
	if newVersion.ParentVersionID == nil || *newVersion.ParentVersionID != team.version.ID || newVersion.VersionNo != 4 {
		t.Fatal(newVersion)
	}
	restored, err = team.workingSource()
	check(err)
	if restored != (draftSource{}) {
		t.Fatal("published draft still visible in source workspace")
	}
	// Recreate the committed pointer left by a failed unlink.
	check(os.WriteFile(team.path("current"), manifest, 0600))
	if _, err = team.Commit(t.Context(), d.Revision); !IsInvalid(err) {
		t.Fatal("draft committed twice")
	}
	next, err := team.load()
	check(err)
	if next.Revision != team.version.ID {
		t.Fatal("published asset loaded as a draft")
	}
	check(team.resetSource(draftSource{HTML: "<p>另一版</p>"}))
	_, err = team.render(t.Context(), "reviewer")
	check(err)
	pending, err := team.submit()
	check(err)
	check(team.Decide(pending["revision"].(string), true))
	_, err = os.Stat(team.store.Path(render.PageKey(newVersion.StorageKey, 1)))
	check(err)
}

func TestRejectInvalidAnswerBeforeLaunch(t *testing.T) {
	team := new(Team)
	for _, m := range []Message{
		{Role: "advisor", Option: "A"},
		{Role: "advisor", Reply: "q1", Option: "B", Text: "另一个回答"},
		{Role: "editor", Reply: "q2", Text: "  "},
	} {
		if err := team.Send(t.Context(), m); !IsInvalid(err) {
			t.Errorf("expected invalid answer: %v", err)
		}
	}
}

func TestSharedWorkspace(t *testing.T) {
	store, err := render.New(t.TempDir(), "")
	if err != nil {
		t.Fatal(err)
	}
	team := Team{dir: t.TempDir(), store: store, version: postgres.ResumeVersion{ID: "v1", StorageKey: "asset"}, changed: make(chan struct{})}
	must := func(err error) {
		t.Helper()
		if err != nil {
			t.Fatal(err)
		}
	}
	must(os.Mkdir(store.Path("asset"), 0700))
	must(os.WriteFile(store.Path("asset/resume.pdf"), []byte("PDF"), 0600))
	must(os.WriteFile(store.Path("asset/page-1.png"), []byte("PNG"), 0600))
	must(os.WriteFile(store.Path("asset/private"), []byte("private"), 0600))
	must(team.prepareWorkspace())
	for _, name := range []string{"resume.pdf", "page-1.png"} {
		_, err := os.Stat(filepath.Join(team.dir, "original", name))
		must(err)
	}
	if _, err = os.Stat(filepath.Join(team.dir, "original", "private")); !os.IsNotExist(err) {
		t.Fatal("unexpected source file")
	}
	write := func(name, body string) {
		t.Helper()
		must(os.WriteFile(filepath.Join(team.dir, "draft", name), []byte(body), 0600))
	}
	write("resume.html", "<p>one</p>")
	write("resume.css", "p{color:red}")
	must(team.prepareWorkspace())
	src, err := team.workingSource()
	must(err)
	if src.HTML != "<p>one</p>" || src.CSS != "p{color:red}" {
		t.Fatal(src)
	}
	write("resume.css", "")
	src, err = team.workingSource()
	must(err)
	if src.CSS != "" || src.HTML != "<p>one</p>" {
		t.Fatal(src)
	}
	must(team.clearPublishedSource(draftSource{HTML: "earlier"}))
	latest, err := team.workingSource()
	must(err)
	if latest != src {
		t.Fatal("new edits lost after publishing")
	}
	must(team.persist(draft{draftSource: src, Revision: "snapshot", Submitted: true}))
	must(team.Decide("snapshot", false))
	src, err = team.workingSource()
	must(err)
	if src != (draftSource{}) {
		t.Fatal("rejected content left on disk")
	}
}
