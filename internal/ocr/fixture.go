package ocr

import (
	"context"
	"fmt"
)

// Fixture matches the synthetic resume used in integration tests.
type Fixture struct{}

func (Fixture) Submit(context.Context, string, bool) (string, error) {
	return "fixture", nil
}

func (Fixture) Wait(_ context.Context, _ string, page int) (Result, error) {
	return Result{Blocks: []Block{
		{ID: fmt.Sprintf("P%d-B01", page), Label: "text", Text: "求职意向：后端开发实习 / Go / API / PostgreSQL | 深圳 | sample@example.com", Quad: Quad{{.195, .12}, {.805, .12}, {.805, .134}, {.195, .134}}},
		{ID: fmt.Sprintf("P%d-B02", page), Label: "text", Text: "库存台账 · Go / PostgreSQL", Quad: Quad{{.101, .271}, {.398, .271}, {.398, .29}, {.101, .29}}},
		{ID: fmt.Sprintf("P%d-B03", page), Label: "text", Text: "面向社团物品出入库登记，实现库存记录及查询接口，并用 PostgreSQL 保存数据。", Quad: Quad{{.149, .308}, {.84, .308}, {.84, .325}, {.149, .325}}},
	}}, nil
}
