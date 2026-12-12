package ocr

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestPaddlePage(t *testing.T) {
	var url string
	server := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/result" && r.Header.Get("Authorization") != "Bearer example" {
			t.Error("missing authentication")
		}
		switch r.URL.Path {
		case "/jobs":
			if err := r.ParseMultipartForm(1024); err != nil {
				t.Error(err)
				return
			}
			var opts map[string]any
			if err := json.Unmarshal([]byte(r.PostFormValue("optionalPayload")), &opts); err != nil {
				t.Error(err)
			}
			if r.PostFormValue("model") != "PaddleOCR-VL-1.8" || opts["layoutShapeMode"] != "quad" || opts["layoutUnclipRatio"] != 1.0 || opts["useDocOrientationClassify"] != true || opts["useLayoutDeform"] != true || opts["useDocUnwarping"] != false {
				t.Errorf("unexpected options %v", opts)
			}
			file, header, err := r.FormFile("file")
			if err != nil {
				t.Error(err)
				return
			}
			defer file.Close()
			data, err := io.ReadAll(file)
			if err != nil || header.Filename != "page.png" || string(data) != "image" {
				t.Error("missing file")
			}
			fmt.Fprint(w, `{"code":0,"data":{"jobId":"123"}}`)
		case "/jobs/123":
			fmt.Fprintf(w, `{"code":0,"data":{"state":"done","resultUrl":{"jsonUrl":%q}}}`, url+"/result?signature=private")
		case "/result":
			if r.Header.Get("Authorization") != "" {
				t.Error("token sent to download URL")
			}
			fmt.Fprintln(w, `{"result":{"layoutParsingResults":[{"prunedResult":{"width":100,"height":200,"doc_preprocessor_res":{"angle":90},"parsing_res_list":[
                {"block_label":"header","block_content":"页眉","block_order":null,"block_quad":[[10,5],[90,4],[90,18],[10,18]]},
                {"block_label":"text","block_content":"左栏下方","block_order":1,"block_quad":[[0,120],[45,120],[45,160],[0,160]]},
                {"block_label":"text","block_content":"右栏上方","block_order":2,"block_quad":[[51,40],[100,40],[100,55],[51,55]]}
            ]}}]}}`)
		case "/jobs/broken":
			fmt.Fprint(w, `{"code":0,"data":{"state":"failed","errorMsg":"private"}}`)
		default:
			http.NotFound(w, r)
		}
	}))
	defer server.Close()
	url = server.URL
	p, err := NewPaddle("example")
	if err != nil {
		t.Fatal(err)
	}
	p.jobs, p.client = url+"/jobs", server.Client()
	file := filepath.Join(t.TempDir(), "original-name.png")
	if err := os.WriteFile(file, []byte("image"), 0600); err != nil {
		t.Fatal(err)
	}
	id, err := p.Submit(t.Context(), file, true)
	if err != nil {
		t.Fatal(err)
	}
	result, err := p.Wait(t.Context(), id, 2)
	if err != nil {
		t.Fatal(err)
	}
	if result.Angle != 90 || len(result.Blocks) != 3 || result.Blocks[0].ID != "P2-B01" || result.Blocks[0].Order != nil || result.Blocks[1].Text != "左栏下方" || result.Blocks[2].Quad[0] != [2]float64{.51, .2} {
		t.Fatalf("wrong blocks: %+v", result)
	}
	if _, err := p.Wait(t.Context(), "broken", 1); err == nil || strings.Contains(err.Error(), "private") {
		t.Errorf("unexpected error: %v", err)
	}
}
