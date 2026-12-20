"""Desktop/mobile browser smoke test for a running fixture-mode application."""
import argparse
import os
import re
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
        upload("后端开发实习")
        expect(page.get_by_role("heading", name="后端开发实习")).to_be_visible()
        img = page.get_by_role("img", name="V1 简历第 1 页")
        expect(img).to_be_visible()
        assert img.evaluate("(img) => img.complete && img.naturalWidth > 0")
        page.get_by_label("岗位 JD 或补充信息").fill("JD：必须具备 Go 开发经验。")
        page.get_by_role("button", name=re.compile("开始评审|解析完成后自动评审")).click()
        expect(page.get_by_role("button", name="根据意见生成改版")).to_be_visible(timeout=30000)
        expect(page.locator(".finding")).to_have_count(3)
        page.get_by_role("button", name="定位第 1 页", exact=True).first.click()
        expect(page.locator(".annotation.selected")).to_have_count(1)
        expect(page.locator(".annotation.selected polygon")).to_have_count(1)
        page.get_by_role("group", name="意见筛选").get_by_role("button", name="内容审阅", exact=True).click()
        expect(page.locator(".finding")).to_have_count(1)
        page.get_by_role("button", name="全部", exact=True).click()
        if screenshots:
            page.screenshot(path=screenshots / "02-review.png", full_page=True)
        page.reload()
        expect(page.locator(".finding")).to_have_count(3)
        page.get_by_role("button", name=re.compile("执行过程")).click()
        expect(page.locator(".agent-lane")).to_have_count(3)
        expect(page.locator(".agent-lane .trace-data")).to_have_count(3)
        expect(page.get_by_text("本地演示已提交一条示例意见。").first).to_be_visible()
        page.get_by_role("button", name="播放过程").click()
        expect(page.get_by_role("button", name="暂停回放")).to_be_visible()
        page.get_by_role("button", name="暂停回放").click()
        page.get_by_role("button", name="显示全部记录").click()
        expect(page.locator(".trace-data").first).to_be_visible()
        if screenshots:
            page.screenshot(path=screenshots / "02-replay.png")
        page.get_by_role("button", name="命名").click()
        page.get_by_label("版本名称").fill("投递版")
        page.get_by_role("button", name="保存", exact=True).click()
        expect(page.get_by_text("投递版")).to_be_visible()
        page.locator(".download-menu summary").click()
        with page.expect_download() as download:
            page.get_by_role("link", name="原件 · sample.pdf").click()
        assert download.value.suggested_filename == "sample.pdf"
        page.get_by_role("button", name="根据意见生成改版").click()
        expect(page.get_by_role("region", name="版本对比")).to_be_visible(timeout=45000)
        expect(page.get_by_role("heading", name="复评对比")).to_be_visible()
        page.get_by_role("button", name="按原条件复评").click()
        expect(page.get_by_text("原版 9/10（+1）")).to_have_count(2, timeout=15000)
        expect(page.locator(".finding")).to_have_count(0)
        page.get_by_role("button", name="查看评审详情").click()
        expect(page.locator(".finding")).to_have_count(1)
        page.get_by_role("button", name="收起评审详情").click()
        if screenshots:
            page.screenshot(path=screenshots / "03-compare.png", full_page=True)

        page.get_by_role("button", name="上传新版本").click()
        upload()
        expect(page.get_by_role("img", name="V3 简历第 1 页")).to_be_visible()
        page.locator(".version-item").first.click()
        expect(page.get_by_role("img", name="V1 简历第 1 页")).to_be_visible()
        page.reload()
        expect(page.get_by_role("img", name="V1 简历第 1 页")).to_be_visible()
        page.get_by_role("link", name="我的简历").first.click()
        expect(page.get_by_text("3 个版本")).to_be_visible()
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
        small.get_by_role("link", name="评审", exact=True).click()
        expect(small.get_by_label("岗位 JD 或补充信息")).to_be_in_viewport()
        if screenshots:
            small.screenshot(path=screenshots / "05-mobile.png", full_page=True)
        mobile.close()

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
