package dev.panoterm.term

import dev.panoterm.term.PanoText.Cell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The table lens, reader mode, approval prompt, Claude Code selection and search helpers, by
 * example (ported from the former JavaScript tests app/src/test/js/tables.test.js and
 * select.test.js; PanoTextDifferentialTest compares the whole behavior with the old code).
 */
class PanoTextTest {
    private fun lines(s: String) = s.removePrefix("\n").split('\n')
    private val T = PanoText
    private fun rows(t: PanoText.Table) = t.rows

    // ---------- findTables ----------

    @Test fun boxTableWithHeader() {
        val t = T.findTables(lines("""
┌────────┬──────────────┐
│ 앱     │ 장점         │
├────────┼──────────────┤
│ Termius│ 깔끔한 UI    │
│ JuiceSSH│ 무료        │
└────────┴──────────────┘"""))
        assertEquals(1, t.size)
        assertTrue(t[0].header)
        assertEquals(listOf(listOf("앱", "장점"), listOf("Termius", "깔끔한 UI"), listOf("JuiceSSH", "무료")), rows(t[0]))
    }

    @Test fun markdownTable() {
        val t = T.findTables(lines("""
| 이름 | 값 |
|------|----|
| a    | 1  |
| b    | 2  |"""))
        assertEquals(1, t.size)
        assertTrue(t[0].header)
        assertEquals(listOf(listOf("이름", "값"), listOf("a", "1"), listOf("b", "2")), rows(t[0]))
    }

    @Test fun markdownAlignmentColons() {
        val t = T.findTables(lines("""
| k | v |
|:--|--:|
| x | 1 |"""))
        assertEquals(1, t.size)
        assertTrue(t[0].header)
        assertEquals(listOf(listOf("k", "v"), listOf("x", "1")), rows(t[0]))
    }

    @Test fun multiLineCellsAreJoined() {
        val t = T.findTables(lines("""
┌──────┬────────────┐
│ 항목 │ 설명       │
├──────┼────────────┤
│ 표   │ 큰 글씨로  │
│      │ 다시 보기  │
├──────┼────────────┤
│ 넓게 │ 120열      │
└──────┴────────────┘"""))
        assertEquals(1, t.size)
        assertTrue(t[0].header)
        assertEquals(listOf(listOf("항목", "설명"), listOf("표", "큰 글씨로 다시 보기"), listOf("넓게", "120열")), rows(t[0]))
    }

    @Test fun softWrappedRowParsesWhole() {
        val wrapped = "│ 아주 긴 첫 번째 칸 내용이 여기 있음 │ 두 번째 칸도 길어서 터미널 폭을 넘어감 │"
        val t = T.findTables(listOf("┌───┬───┐", "│ A │ B │", "├───┼───┤", wrapped, "└───┴───┘"))
        assertEquals(1, t.size)
        assertEquals(listOf("아주 긴 첫 번째 칸 내용이 여기 있음", "두 번째 칸도 길어서 터미널 폭을 넘어감"), rows(t[0])[1])
    }

    @Test fun tableWithoutHeaderSeparator() {
        val t = T.findTables(lines("""
┌───┬───┐
│ a │ 1 │
│ b │ 2 │
└───┴───┘"""))
        assertEquals(1, t.size)
        assertFalse(t[0].header)
        assertEquals(listOf(listOf("a", "1"), listOf("b", "2")), rows(t[0]))
    }

    @Test fun shortRowsArePadded() {
        val t = T.findTables(listOf("| a | b | c |", "|---|---|---|", "| 1 | 2 |"))
        assertEquals(1, t.size)
        assertEquals(listOf("1", "2", ""), rows(t[0])[1])
    }

    @Test fun doubleHeavyAndMixedBoxes() {
        val expected = listOf(PanoText.Table(true, listOf(listOf("a", "b"), listOf("1", "2"))))
        assertEquals(expected, T.findTables(lines("""
╔═══╦═══╗
║ a ║ b ║
╠═══╬═══╣
║ 1 ║ 2 ║
╚═══╩═══╝""")))
        assertEquals(expected, T.findTables(lines("""
┏━━━┳━━━┓
┃ a ┃ b ┃
┣━━━╋━━━┫
┃ 1 ┃ 2 ┃
┗━━━┻━━━┛""")))
        assertEquals(expected, T.findTables(lines("""
┏━━━┳━━━┓
┃ a ┃ b ┃
┡━━━╇━━━┩
│ 1 │ 2 │
└───┴───┘""")))
    }

    @Test fun twoTablesOldestFirst() {
        val t = T.findTables(lines("""
| a | b |
|---|---|
| 1 | 2 |
사이 문단
┌───┬───┐
│ c │ d │
├───┼───┤
│ 3 │ 4 │
└───┴───┘"""))
        assertEquals(2, t.size)
        assertEquals(listOf("a", "b"), rows(t[0])[0])
        assertEquals(listOf("c", "d"), rows(t[1])[0])
    }

    @Test fun notTables() {
        assertEquals(emptyList<PanoText.Table>(), T.findTables(lines("""
╭──────────────────────────╮
│ > 무엇을 할까요?          │
╰──────────────────────────╯""")))
        assertEquals(emptyList<PanoText.Table>(), T.findTables(listOf("hello", "world")))
        assertEquals(emptyList<PanoText.Table>(), T.findTables(listOf("────────────")))
        assertEquals(emptyList<PanoText.Table>(), T.findTables(listOf("┌────┐", "│ a  │", "│ b  │", "└────┘")))
        assertEquals(emptyList<PanoText.Table>(), T.findTables(listOf("| a | b |", "| 1 | 2 |")))
    }

    @Test fun isBorder() {
        assertTrue(T.isBorder("├────┼────┤"))
        assertTrue(T.isBorder("|----|----|"))
        assertTrue(T.isBorder("+----+----+"))
        assertFalse(T.isBorder("│ a │ b │"))
        assertFalse(T.isBorder("--"))
        assertFalse(T.isBorder("- a - b -"))
    }

    // ---------- tablesToCards / readerText ----------

    @Test fun tablesToCards() {
        assertEquals(listOf("비교:", "▸ 앱: Termius", "   장점: 깔끔한 UI", "", "▸ 앱: JuiceSSH", "   장점: 무료", "", "끝"), T.tablesToCards(lines("""
비교:
| 앱 | 장점 |
|----|------|
| Termius | 깔끔한 UI |
| JuiceSSH | 무료 |
끝""")))
        assertEquals(listOf("▸ a", "   1", "", "▸ b", "   2", ""), T.tablesToCards(listOf("┌───┬───┐", "│ a │ 1 │", "│ b │ 2 │", "└───┴───┘")))
        val box = listOf("╭────╮", "│ hi │", "╰────╯")
        assertEquals(box, T.tablesToCards(box))
    }

    @Test fun readerTextLast() {
        val text = T.readerText(listOf("⏺ 첫 답변", "내용", "> 사용자 질문", "⏺ 두 번째 답변   ", "| a | b |", "|---|---|", "| 1 | 2 |", "", "  "), "last")
        assertEquals("⏺ 두 번째 답변\n▸ a: 1\n   b: 2\n", text)
        assertEquals("● 답\ny", T.readerText(listOf("x", "● 답", "y"), "last"))
        val many = (0 until 500).map { "l$it" }
        val r = T.readerText(many, "last").split('\n')
        assertEquals(400, r.size)
        assertEquals("l100", r[0])
    }

    // ---------- findPrompt ----------

    @Test fun approvalPromptInBox() {
        val p = T.findPrompt(lines("""
╭───────────────────────────────────────────╮
│ Bash command                              │
│   npm test                                │
│ Do you want to proceed?                   │
│ ❯ 1. Yes                                  │
│   2. Yes, and don't ask again for npm     │
│   3. No, and tell Claude what to do (esc) │
╰───────────────────────────────────────────╯"""))
        assertEquals(PanoText.Prompt("Do you want to proceed?", listOf(
            "1" to "Yes", "2" to "Yes, and don't ask again for npm", "3" to "No, and tell Claude what to do (esc)",
        )), p)
    }

    @Test fun promptWithoutBox() {
        val p = T.findPrompt(listOf("이 파일을 수정하시겠습니까? 진행하시겠어요?", "› 1. 예  (Enter)", "  2. 아니오"))
        assertEquals(listOf("1" to "예", "2" to "아니오"), p!!.opts)
        val q = T.findPrompt(listOf("Do you want A?", "1. a", "2. b", "Would you like B?", "1. c", "2. d"))
        assertEquals("Would you like B?", q!!.q)
        assertEquals(listOf("c", "d"), q.opts.map { it.second })
        assertNull(T.findPrompt(listOf("1. a", "2. b")))
        assertNull(T.findPrompt(listOf("Do you want to proceed?", "1. Yes")))
        assertNull(T.findPrompt(emptyList()))
    }

    // ---------- findAll ----------

    @Test fun findAll() {
        assertEquals(listOf(0, 7, 13), T.findAll("Error: error ERROR", "error"))
        assertEquals(listOf(0), T.findAll("Error: error ERROR", "Error"))
        assertEquals(listOf(0, 3, 5), T.findAll("한글 한글한글", "한글"))
        assertEquals(listOf(0, 2), T.findAll("aaaa", "aa"))
        assertEquals(emptyList<Int>(), T.findAll("abc", ""))
        assertEquals(emptyList<Int>(), T.findAll("abc", "x"))
    }

    // ---------- Claude Code selection ----------

    private val rule = "─".repeat(60)
    private val box = listOf(
        "                                     ctrl+g to edit in Vim",
        rule,
        "❯ 이것은 긴 프롬프트 테스트입니다. 한 줄을 넘어가도록",
        "  충분히 길게 써서 클로드가 어떻게 줄을 나누는지",
        "  확인합니다",
        "  두번째 줄 short",
        rule,
        "  ⏵⏵ auto mode on (shift+tab to cycle)",
    )

    @Test fun strWidth() {
        assertEquals(3, T.strWidth("abc"))
        assertEquals(5, T.strWidth("한글a"))
    }

    @Test fun inputBoxJoinsWrapsKeepsBreaks() {
        for (i in listOf(2, 3, 4, 5)) {
            assertEquals(PanoText.RowRange(2, 5, "이것은 긴 프롬프트 테스트입니다. 한 줄을 넘어가도록 충분히 길게 써서 클로드가 어떻게 줄을 나누는지 확인합니다\n두번째 줄 short"), T.claudeInput(box, i, 60))
        }
        for (i in listOf(0, 1, 6, 7)) assertNull(T.claudeInput(box, i, 60))
        assertNull(T.claudeInput(listOf(rule, "❯ ", rule), 1, 60))
        val url = "https://example.com/" + "a".repeat(60)
        assertEquals(url, T.claudeInput(listOf(rule, "❯ " + url.take(56), "  " + url.substring(56), rule), 2, 60)!!.text)
        assertEquals(PanoText.RowRange(1, 2, "hello there\nsecond"), T.claudeInput(lines("""
╭──────────────────────────────╮
│ > hello there                │
│   second                     │
╰──────────────────────────────╯"""), 1, 32))
        assertNull(T.claudeInput(listOf(rule, " Bash command", "   ls", " ❯ 1. Yes", "   2. No", rule), 3, 60))
    }

    private val chat = lines("""
❯ 도구 쓰지 말고, 짧은 답을 보여줘
● 주제를 따로 정하지 않으셔서, 짧은 예시로 답할게요.
  OS에서는 약 11Gi로 보이는 게 정상이에요.

  아래 명령으로 볼 수 있어요.

    free -h

● Bash(ls -1)
  ⎿  a.txt
     b.txt
✻ Brewed for 3s""")

    @Test fun messageBlocks() {
        for (i in listOf(1, 2, 3, 4, 6)) {
            assertEquals(PanoText.RowRange(1, 6, "주제를 따로 정하지 않으셔서, 짧은 예시로 답할게요.\nOS에서는 약 11Gi로 보이는 게 정상이에요.\n\n아래 명령으로 볼 수 있어요.\n\n  free -h"), T.claudeBlock(chat, i, 0))
        }
        assertEquals(PanoText.RowRange(8, 10, "Bash(ls -1)\na.txt\nb.txt"), T.claudeBlock(chat, 10, 0))
        assertEquals(PanoText.RowRange(0, 0, "도구 쓰지 말고, 짧은 답을 보여줘"), T.claudeBlock(chat, 0, 0))
        assertNull(T.claudeBlock(chat, 11, 0))
        assertNull(T.claudeBlock(lines("\$ ls\nfoo\n  bar"), 2, 0))
        val rows = listOf(
            "● 첫 문장입니다. 두 번째 문장은 조금 더 길어서 화면",
            "  폭을 넘어가니까 다음 줄로 이어집니다! 버전 3.5도",
            "  있어요",
            "  - 목록 항목 하나",
            "  - 목록 항목 둘",
            "",
            "  새 문단입니다.",
        )
        assertEquals("첫 문장입니다. 두 번째 문장은 조금 더 길어서 화면 폭을 넘어가니까 다음 줄로 이어집니다! 버전 3.5도 있어요\n" +
            "- 목록 항목 하나\n- 목록 항목 둘\n\n새 문단입니다.", T.claudeBlock(rows, 3, 55)!!.text)
    }

    private val reply = lines("""
● 첫 문장입니다. 두 번째 문장은 조금 더 길어서
  다음 줄로 넘어갑니다! 버전 3.5도 있어요
  - 목록 항목 하나. 둘째 문장
  - 목록 항목 둘

  새 문단입니다.""")

    @Test fun sentences() {
        val col = T.strWidth("● 첫 문장입니다. ")
        val r = T.sentenceAt(reply, 0, col, 40, null)!!
        assertEquals("두 번째 문장은 조금 더 길어서 다음 줄로 넘어갑니다!", r.text)
        assertEquals(Cell(0, col), r.s)
        assertEquals(1, r.e.row)
        assertEquals(T.strWidth("  다음 줄로 넘어갑니다!") - 1, r.e.col)
        assertEquals("첫 문장입니다.", T.sentenceAt(reply, 0, 3, 40, null)!!.text)
        assertEquals("버전 3.5도 있어요", T.sentenceAt(reply, 1, T.strWidth("  다음 줄로 넘어갑니다! 버"), 40, null)!!.text)
        assertEquals("- 목록 항목 하나.", T.sentenceAt(reply, 2, 6, 40, null)!!.text)
        assertEquals("둘째 문장", T.sentenceAt(reply, 2, T.strWidth("  - 목록 항목 하나. 둘"), 40, null)!!.text)
        assertNull(T.sentenceAt(reply, 4, 0, 40, null))
    }

    @Test fun paragraphs() {
        val p = T.paragraphAt(reply, 1, 40, null)!!
        assertEquals("첫 문장입니다. 두 번째 문장은 조금 더 길어서 다음 줄로 넘어갑니다! 버전 3.5도 있어요", p.text)
        assertEquals(Cell(0, 2), p.s)
        assertEquals(1, p.e.row)
        assertEquals("- 목록 항목 둘", T.paragraphAt(reply, 3, 40, null)!!.text)
        assertEquals("새 문단입니다.", T.paragraphAt(reply, 5, 40, null)!!.text)
        assertEquals("if (a) {\nb();\n}", T.paragraphAt(listOf("  if (a) {", "    b();", "  }"), 1, 40, null)!!.text)
        assertEquals("abcdefghijklm", T.paragraphAt(listOf("abcdefghij", "klm"), 1, 10, listOf(false, true))!!.text)
    }
}
