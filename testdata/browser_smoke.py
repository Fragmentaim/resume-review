"""Desktop/mobile browser smoke test for a running local application."""
import argparse
import os
import uuid
from pathlib import Path

from playwright.sync_api import expect, sync_playwright
from inbox import read_code

BASE = "http://127.0.0.1:8081"
PDF = Path(__file__).with_name("sample.pdf")


def run(base, chrome, screenshots):
    account = f"browser-{uuid.uuid4().hex[:8]}@example.test"
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(executable_path=chrome, headless=True)
        context = browser.new_context(viewport={"width": 1440, "height": 1000}, accept_downloads=True)
        page = context.new_page()
        exceptions = []
        page.on("pageerror", lambda err: exceptions.append(str(err)))
        page.goto(base)
        if screenshots:
            page.screenshot(path=screenshots / "01-auth.png")
        def login(address):
            page.get_by_role("textbox", name="邮箱").fill(address)
            page.get_by_role("button", name="获取验证码").click()
            expect(page.get_by_label("验证码", exact=True)).to_be_visible()
            page.get_by_label("验证码", exact=True).fill(read_code(address))
            page.get_by_role("button", name="登录", exact=True).click()

        login(account)
        expect(page.get_by_role("heading", name="我的简历")).to_be_visible()

        def upload(title=None):
            page.locator("input[type=file]").set_input_files(PDF)
            if title:
                page.get_by_placeholder("默认使用文件名").fill(title)
            page.get_by_role("button", name="确认上传").click()

        page.get_by_role("button", name="上传简历").click()
        page.route("**/pages/1?*", lambda route: route.abort(), times=1)
        upload("后端开发实习")
        page.locator(".paper").get_by_role("button", name="重试").first.click(timeout=10000)
        expect(page.get_by_role("heading", name="后端开发实习")).to_be_visible()
        img = page.get_by_role("img", name="V1 简历第 1 页")
        expect(img).to_be_visible()
        expect(img).to_have_js_property("complete", True)
        assert img.evaluate("(img) => img.naturalWidth > 0")
        expect(page.get_by_role("region", name="简评团队")).to_be_visible()
        for member in ["编辑师", "设计师", "审查员", "简历顾问"]:
            page.get_by_label("切换会话").click()
            page.get_by_role("button", name=member, exact=True).click()
            expect(page.get_by_placeholder("发给" + member)).to_be_visible()
        page.get_by_label("切换会话").click()
        page.get_by_role("button", name="顾问对话", exact=True).click()
        page.get_by_text("评审简历").click()
        expect(page.get_by_role("button",name="发送",exact=True)).to_be_enabled()
        if screenshots:
            page.screenshot(path=screenshots / "02-team.png")
        sent = []

        def capture(route):
            sent.append(route.request.post_data_json)
            route.fulfill(status=204)

        page.route("**/team/send", capture)
        composer = page.get_by_label("发送消息")
        composer.dispatch_event("compositionstart")
        composer.press("Enter")
        composer.dispatch_event("compositionend")
        composer.press("Shift+Enter")
        assert not sent and "\n" in composer.input_value()
        composer.fill("请核对项目经历")
        composer.press("Enter")
        expect(page.get_by_text("简历顾问正在思考")).to_be_visible()
        expect(composer).to_be_editable()
        assert len(sent) == 1 and sent[0]["role"] == "advisor"
        page.unroute("**/team/send", capture)
        page.get_by_role("button", name="放大", exact=True).click()
        expect(page.get_by_role("button", name="适合宽度")).to_have_text("110%")
        page.get_by_role("button", name="收起简历").click()
        expect(page.get_by_role("region", name="简历预览")).to_be_hidden()
        page.get_by_role("button", name="展开简历").click()
        page.get_by_role("button", name="重命名").click()
        page.get_by_label("版本名称").press("Escape")
        page.get_by_role("button", name="重命名").click()
        page.get_by_label("版本名称").fill("投递版")
        page.get_by_label("版本名称").press("Enter")
        expect(page.get_by_text("投递版")).to_be_visible()
        page.locator(".download-menu summary").click()
        with page.expect_download() as download:
            page.get_by_role("link", name="原件 · sample.pdf").click()
        assert download.value.suggested_filename == "sample.pdf"
        page.locator(".download-menu summary").click()
        with page.expect_download() as png:
            page.get_by_role("link", name="PNG · 第 1 页").click()
        assert png.value.suggested_filename == "page-1.png"
        assert png.value.path().read_bytes().startswith(b"\x89PNG")
        page.get_by_role("button", name="上传新版本").click()
        upload()
        expect(page.get_by_role("img", name="V2 简历第 1 页")).to_be_visible()
        page.get_by_role("button", name="对比 V1").click()
        expect(page.get_by_role("region",name="版本对比")).to_be_visible()
        page.get_by_role("button",name="切换版本").click()
        page.locator(".version-item").first.click()
        expect(page.get_by_role("img", name="V1 简历第 1 页")).to_be_visible()
        page.reload()
        expect(page.get_by_role("img", name="V1 简历第 1 页")).to_be_visible()
        page.get_by_role("link", name="我的简历").first.click()
        expect(page.get_by_text("2 个版本")).to_be_visible()
        if screenshots:
            page.screenshot(path=screenshots / "04-library.png")
        page.get_by_role("button", name="上传简历").click()
        upload("另一份独立简历")
        expect(page.get_by_role("img", name="V1 简历第 1 页")).to_be_visible()
        doc_url = page.url

        mobile = browser.new_context(viewport={"width": 390, "height": 844}, is_mobile=True, device_scale_factor=1)
        mobile.add_cookies(context.cookies())
        small = mobile.new_page()
        small.goto(doc_url)
        expect(small.get_by_role("heading", name="另一份独立简历")).to_be_visible()
        assert small.evaluate("document.documentElement.scrollWidth === innerWidth")
        small.get_by_role("link", name="对话", exact=True).click()
        expect(small.get_by_label("发送消息")).to_be_in_viewport()
        if screenshots:
            small.screenshot(path=screenshots / "05-mobile.png", full_page=True)
        mobile.close()
        page.get_by_label("管理简历 另一份独立简历").click()
        page.get_by_role("button", name="重命名简历").click()
        page.get_by_role("textbox", name="简历名称").fill("待删除样例")
        page.get_by_role("button", name="保存", exact=True).click()
        page.get_by_label("管理简历 待删除样例").click()
        page.get_by_role("button", name="删除简历").click()
        page.get_by_role("button", name="确认删除").click()
        expect(page.get_by_text("2 个版本")).to_be_visible()
        page.get_by_text("2 个版本").click()
        page.get_by_role("button", name="删除当前版本").click()
        page.get_by_role("button", name="确认删除").click()
        expect(page.get_by_role("img", name="V2 简历第 1 页")).to_be_visible()

        page.get_by_role("link", name="返回我的简历").click()
        page.locator("summary[aria-label=账号菜单]").click()
        page.get_by_role("button", name="退出登录").click()
        expect(page.get_by_role("heading", name="登录简评")).to_be_visible()
        login(os.environ.get("SMOKE_ADMIN_EMAIL", "admin@example.test"))
        page.get_by_role("link", name="管理后台").click()
        page.get_by_role("textbox", name="搜索邮箱").fill(account)
        page.get_by_role("button", name="查询", exact=True).click()
        row = page.get_by_role("row").filter(has_text=account)
        row.get_by_role("button", name="停用", exact=True).click()
        expect(row.get_by_role("button", name="启用", exact=True)).to_be_visible()
        row.get_by_role("button", name="启用", exact=True).click()
        expect(row.get_by_role("button", name="停用", exact=True)).to_be_visible()
        if screenshots:
            page.screenshot(path=screenshots / "06-admin.png")
        assert not exceptions, exceptions
        browser.close()
    print("Desktop and mobile browser verification passed", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", default=BASE)
    parser.add_argument("--chrome", default=os.environ.get("CHROME_PATH"))
    parser.add_argument("--screenshots", type=Path)
    args = parser.parse_args()
    if args.screenshots:
        args.screenshots.mkdir(parents=True, exist_ok=True)
    run(args.base, args.chrome, args.screenshots)
