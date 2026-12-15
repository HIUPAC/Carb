(() => {
  "use strict";

  const palette = {
    standard: { accent: "3F66B1", text: "15223D", paper: "FFFFFF", light: "EDF2FB", slate: "132747" },
    minimal: { accent: "435065", text: "19222E", paper: "FCFCFA", light: "EFF1F2", slate: "293444" },
    "tech-blue": { accent: "2E74D8", text: "142E4D", paper: "F7FBFF", light: "E4F1FF", slate: "102B50" },
    report: { accent: "207969", text: "143C37", paper: "FCFFFE", light: "E6F6F2", slate: "173E37" },
    journal: { accent: "9B5C86", text: "392638", paper: "FFFDFB", light: "F6E9F3", slate: "55334F" },
  };
  const officeFont = "Microsoft YaHei";
  const fileLimit = 24 * 1024 * 1024;
  const chunkSize = 48 * 1024;

  function docxParagraph(text, options = {}) {
    const children = text.split(/\r\n?|\n/).map((part, index) =>
      new docx.TextRun({ text: part, break: index ? 1 : undefined, ...options.run }),
    );
    const { run, ...paragraphOptions } = options;
    return new docx.Paragraph({ ...paragraphOptions, children });
  }

  function docxTable(table, theme) {
    const row = (values, header, index) =>
      new docx.TableRow({
        tableHeader: header,
        children: values.map((value) =>
          new docx.TableCell({
            shading: { fill: header ? theme.light : index % 2 ? "F7F9FC" : theme.paper },
            children: [docxParagraph(value, {
              spacing: { before: 60, after: 60 },
              run: { bold: header, color: header ? theme.accent : theme.text, size: 20 },
            })],
          }),
        ),
      });
    const rows = table.rows.map((values, index) => row(values, false, index));
    if (table.headers.length) rows.unshift(row(table.headers, true, 0));
    const border = { style: docx.BorderStyle.SINGLE, size: 3, color: "DDE5EF" };
    return new docx.Table({
      rows,
      width: { size: 100, type: docx.WidthType.PERCENTAGE },
      margins: { top: 55, bottom: 55, left: 105, right: 105 },
      borders: { top: border, bottom: border, left: border, right: border, insideHorizontal: border, insideVertical: border },
    });
  }

  async function word(spec, theme) {
    const children = [docxParagraph(spec.title, {
      heading: docx.HeadingLevel.TITLE,
      spacing: { before: 0, after: 310 },
      run: { bold: true, color: theme.accent, size: 48 },
    })];
    for (const section of spec.sections) {
      if (section.heading) {
        children.push(docxParagraph(section.heading, {
          heading: docx.HeadingLevel.HEADING_1,
          keepNext: true,
          spacing: { before: 240, after: 125 },
          run: { bold: true, color: theme.accent, size: 31 },
        }));
      }
      for (const paragraph of section.paragraphs) {
        children.push(docxParagraph(paragraph, { spacing: { after: 135, line: 340 } }));
      }
      for (const bullet of section.bullets) {
        children.push(docxParagraph(bullet, { bullet: { level: 0 }, spacing: { after: 95, line: 320 } }));
      }
      if (section.table) children.push(docxTable(section.table, theme));
    }
    const document = new docx.Document({
      creator: "Flair",
      title: spec.title,
      styles: {
        default: {
          document: {
            run: { size: 22, color: theme.text, font: { ascii: "Aptos", hAnsi: "Aptos", eastAsia: officeFont } },
          },
        },
      },
      sections: [{
        properties: {
          page: {
            size: { width: 11906, height: 16838 },
            margin: { top: 1100, bottom: 1100, left: 1100, right: 1100 },
          },
        },
        children,
      }],
    });
    return docx.Packer.toArrayBuffer(document);
  }

  function slideText(slide, text, box, options = {}) {
    if (!text) return;
    slide.addText(text, {
      ...box,
      ...options,
      margin: 0,
      fontFace: officeFont,
      valign: "mid",
      fit: "shrink",
      breakLine: false,
      lang: "zh-CN",
    });
  }

  function slideList(slide, values, box, color) {
    if (!values.length) return;
    const rowHeight = Math.min(0.8, box.h / values.length);
    values.forEach((value, index) => {
      slideText(slide, "•", { x: box.x, y: box.y + index * rowHeight, w: 0.24, h: rowHeight }, {
        bold: true, fontSize: 17, color,
      });
      slideText(slide, value, { x: box.x + 0.34, y: box.y + index * rowHeight, w: box.w - 0.34, h: rowHeight - 0.04 }, {
        fontSize: 20, color,
      });
    });
  }

  function addRectangle(slide, ppt, x, y, w, h, fill) {
    slide.addShape(ppt.ShapeType.rect, { x, y, w, h, fill: { color: fill }, line: { transparency: 100 } });
  }

  function contentSlide(ppt, slide, page, theme, index, total) {
    slide.background = { color: theme.paper };
    addRectangle(slide, ppt, 0.69, 0.58, 0.48, 0.05, theme.accent);
    slideText(slide, page.title, { x: 0.69, y: 0.79, w: 11.85, h: 0.8 }, {
      fontSize: 33, bold: true, color: theme.text,
    });
    if (page.subtitle) {
      slideText(slide, page.subtitle, { x: 0.71, y: 1.65, w: 11.7, h: 0.4 }, { fontSize: 13, color: theme.accent });
    }
    slideText(slide, "Flair", { x: 0.72, y: 7.03, w: 1.2, h: 0.23 }, { fontSize: 10, color: theme.accent });
    slideText(slide, `${index + 1} / ${total}`, { x: 11.43, y: 7.03, w: 1.2, h: 0.23 }, {
      fontSize: 10, color: theme.accent, align: "right",
    });

    if (page.layout === "image") {
      addRectangle(slide, ppt, 6.37, 2.13, 6.22, 4.63, theme.light);
      const scale = Math.min(5.9 / page.imageWidth, 4.31 / page.imageHeight);
      const w = page.imageWidth * scale;
      const h = page.imageHeight * scale;
      slide.addImage({
        data: page.imageData,
        x: 6.53 + (5.9 - w) / 2,
        y: 2.29 + (4.31 - h) / 2,
        w,
        h,
        altText: page.title,
      });
      slideList(slide, page.bullets, { x: 0.75, y: 2.16, w: 5.27, h: 4.58 }, theme.text);
    } else if (page.layout === "two-column") {
      addRectangle(slide, ppt, 0.69, 2.14, 5.77, 4.61, theme.light);
      addRectangle(slide, ppt, 6.83, 2.14, 5.77, 4.61, theme.light);
      slideList(slide, page.bullets, { x: 0.96, y: 2.32, w: 5.21, h: 4.18 }, theme.text);
      slideList(slide, page.rightBullets, { x: 7.1, y: 2.32, w: 5.21, h: 4.18 }, theme.text);
    } else {
      if (page.layout === "summary") addRectangle(slide, ppt, 0.69, 2.13, 11.91, 4.62, theme.light);
      slideList(slide, page.bullets, { x: 1.01, y: 2.22, w: 11.28, h: 4.43 }, theme.text);
    }
  }

  async function presentation(spec, theme) {
    const ppt = new PptxGenJS();
    ppt.layout = "LAYOUT_WIDE";
    ppt.author = "Flair";
    ppt.title = spec.title;
    ppt.lang = "zh-CN";
    spec.slides.forEach((page, index) => {
      const slide = ppt.addSlide();
      if (page.layout === "cover") {
        slide.background = { color: theme.slate };
        addRectangle(slide, ppt, 0.9, 1.16, 0.76, 0.08, theme.accent);
        slideText(slide, page.title, { x: 0.9, y: 1.58, w: 11.45, h: 1.68 }, {
          fontSize: 48, bold: true, color: "FFFFFF",
        });
        slideText(slide, page.subtitle, { x: 0.92, y: 3.49, w: 10.8, h: 0.67 }, { fontSize: 23, color: theme.light });
        slideList(slide, page.bullets, { x: 0.92, y: 4.31, w: 10.8, h: 2.5 }, theme.light);
      } else {
        contentSlide(ppt, slide, page, theme, index, spec.slides.length);
      }
    });
    return ppt.write({ outputType: "arraybuffer", compression: true });
  }

  async function spreadsheet(spec, theme) {
    const book = new ExcelJS.Workbook();
    book.creator = "Flair";
    book.title = spec.title;
    for (const source of spec.sheets) {
      const hasHeaders = source.headers.length > 0;
      const sheet = book.addWorksheet(source.name, {
        properties: { defaultRowHeight: 19 },
        views: hasHeaders ? [{ state: "frozen", ySplit: 1 }] : [],
      });
      if (hasHeaders) sheet.addRow(source.headers);
      for (const values of source.rows) sheet.addRow(values);
      const columnCount = Math.max(source.headers.length, ...source.rows.map(row => row.length));
      for (let column = 1; column <= columnCount; column++) {
        const rows = source.rows.map(row => row[column - 1]);
        rows.unshift(source.headers[column - 1]);
        const maxWidth = Math.max(0, ...rows.map(value =>
          value == null ? 0 : Math.max(...String(value).split("\n").map(line =>
            [...line].reduce((width, point) => width + (point.codePointAt(0) > 255 ? 2 : 1), 0),
          )),
        ));
        sheet.getColumn(column).width = Math.max(11, Math.min(46, maxWidth + 3));
      }
      for (let index = 1; index <= sheet.rowCount; index++) {
        const row = sheet.getRow(index);
        const header = hasHeaders && index === 1;
        for (let column = 1; column <= columnCount; column++) {
          const cell = row.getCell(column);
          cell.font = { name: officeFont, size: 11, bold: header, color: { argb: "FF" + (header ? "FFFFFF" : theme.text) } };
          cell.alignment = { vertical: "middle", wrapText: true };
          if (header || index % 2 === 0) {
            cell.fill = { type: "pattern", pattern: "solid", fgColor: { argb: "FF" + (header ? theme.accent : theme.light) } };
          }
        }
      }
      if (hasHeaders) sheet.autoFilter = { from: { row: 1, column: 1 }, to: { row: 1, column: columnCount } };
    }
    return book.xlsx.writeBuffer();
  }

  function send(message) {
    window.FlairRenderer.postMessage(JSON.stringify(message));
  }

  function encode(chunk) {
    let binary = "";
    for (let index = 0; index < chunk.length; index += 8192) {
      binary += String.fromCharCode(...chunk.subarray(index, index + 8192));
    }
    return btoa(binary);
  }

  async function render({ requestId, format, spec }) {
    try {
      const theme = palette[spec.template] || palette.standard;
      let result;
      switch (format) {
        case "docx": result = await word(spec, theme); break;
        case "pptx": result = await presentation(spec, theme); break;
        case "xlsx": result = await spreadsheet(spec, theme); break;
        default: throw new Error("不支持的 Office 文件格式");
      }
      const bytes = new Uint8Array(result);
      if (!bytes.length || bytes.length > fileLimit) throw new Error("成品文件太大或为空");
      send({ kind: "begin", requestId, bytes: bytes.length });
      for (let offset = 0, part = 0; offset < bytes.length; offset += chunkSize, part++) {
        send({ kind: "part", requestId, part, data: encode(bytes.subarray(offset, offset + chunkSize)) });
      }
      send({ kind: "end", requestId });
    } catch (failure) {
      send({ kind: "error", requestId, message: String(failure?.message || "Office 文件生成失败") });
    }
  }

  let incoming = null;
  const renderer = window.FlairRenderer;
  renderer.onmessage = (event) => {
    if (incoming === null) {
      const header = JSON.parse(event.data);
      if (header.kind === "request") incoming = { header, chunks: [] };
    } else if (event.data === "") {
      const { header, chunks } = incoming;
      incoming = null;
      try {
        void render({ ...header, spec: JSON.parse(chunks.join("")) });
      } catch {
        send({ kind: "error", requestId: header.requestId, message: "Office 文件数据无法解析" });
      }
    } else {
      incoming.chunks.push(event.data);
    }
  };
  send({ kind: "ready" });
})();
