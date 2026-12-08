package render

import (
	"math"
	"strings"
	"testing"
)

func TestTextBlocksMergeWrappedBulletAcrossPopplerBlocks(t *testing.T) {
	const text = `<html><body><doc><page width="600" height="800"><flow>
	  <block><line><word xMin="48" yMin="400" xMax="52" yMax="410">•</word>
	    <word xMin="55" yMin="400" xMax="200" yMax="410">构建 TinyML</word></line></block>
	  <block><line><word xMin="55" yMin="415" xMax="130" yMax="425">维特征、自研</word>
	    <word xMin="132" yMin="415" xMax="200" yMax="425">运行时</word></line></block>
	  <block><line><word xMin="48" yMin="430" xMax="52" yMax="440">•</word>
	    <word xMin="55" yMin="430" xMax="180" yMax="440">下一条 下一条</word></line></block>
	</flow><flow>
	  <block><line><word xMin="230" yMin="445" xMax="575" yMax="455">另一栏</word></line></block>
	</flow></page></doc></body></html>`
	blocks, err := readTextBlocks(strings.NewReader(text), []Page{{No: 1, Width: 1125, Height: 1500}})
	if err != nil || len(blocks) != 3 {
		t.Fatalf("got %d blocks, error %v", len(blocks), err)
	}
	if blocks[0].ID != "P1-B01" || !strings.Contains(blocks[0].Text, "自研") {
		t.Fatalf("missing continuation: %+v", blocks[0])
	}
	if math.Abs(blocks[0].Box.Height-25.0/800) > 1e-6 {
		t.Fatalf("whole block should enclose both lines: %+v", blocks[0].Box)
	}
	quote, err := blocks[0].Locate("研")
	if err != nil || math.Abs(quote.Width-75.0/600) > 1e-6 || math.Abs(quote.Y-415.0/800) > 1e-6 {
		t.Fatalf("quote should resolve to the containing text fragment: %+v %v", quote, err)
	}
	if _, err := blocks[1].Locate("下一条"); err == nil {
		t.Fatal("repeated quote should require more context")
	}
	if _, err := blocks[0].Locate("另一栏"); err == nil {
		t.Fatal("a quote should match only within the requested block")
	}
}
