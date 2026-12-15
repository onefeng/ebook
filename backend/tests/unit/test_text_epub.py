from uuid import uuid4
from zipfile import ZIP_STORED, ZipFile

from defusedxml.ElementTree import fromstring

from ebook.models import Book
from ebook.worker.text_epub import write_epub


def test_multiple_sections_and_escape(tmp_path):
    source = tmp_path / "book.txt"
    output = tmp_path / "book.epub"
    book = Book(id=uuid4(), title="A & B", author="作者<一>")
    lines = (
        ["第一卷 开篇", "第一章 <test>", "段落 & 内容"]
        + ["文字" * 60] * 900
        + ["第2章 结束", "最后一段"]
    )
    source.write_text("\n\n".join(lines), encoding="utf-8")
    write_epub(source, output, book)
    with ZipFile(output) as z:
        assert (
            z.infolist()[0].filename == "mimetype"
            and z.infolist()[0].compress_type == ZIP_STORED
        )
        opf = fromstring(z.read("content.opf"))
        assert opf.findtext(".//{*}title") == book.title
        assert opf.findtext(".//{*}creator") == book.author
        pages = {n: fromstring(z.read(n)) for n in z.namelist() if n.endswith(".html")}
        assert len(pages) > 1
        assert [
            p.text for page in pages.values() for p in page.findall(".//{*}p")
        ] == lines
        nav = fromstring(z.read("toc.ncx")).findall(".//{*}navPoint")
        assert len(nav) == 3
        for item in nav:
            name, anchor = item.find("{*}content").attrib["src"].split("#")
            assert pages[name].findtext(f".//{{*}}p[@id='{anchor}']") == item.findtext(
                ".//{*}text"
            )
