package cn.byfragments.resume.revision;

import static cn.byfragments.resume.common.ApiError.conflict;

import cn.byfragments.resume.render.Asset;

record Draft(String html, String css, String revision, Asset preview, boolean submitted) {
    record Source(String html, String css) {}

    Source source() { return new Source(html, css); }

    Draft submit(Source current) {
        if (!source().equals(current)) throw conflict("候选稿已变化，请重新渲染");
        return new Draft(html, css, revision, preview, true);
    }

    Draft accepted() {
        return new Draft(html, css, revision, preview, false);
    }

    boolean awaitingDecision(String expected) {
        return submitted && revision.equals(expected);
    }

    boolean needsRender(Source current, boolean pending) {
        boolean changed = !current.equals(source());
        if (current.html().isBlank() || !changed && !pending) throw conflict("还没有候选稿");
        return changed;
    }
}
