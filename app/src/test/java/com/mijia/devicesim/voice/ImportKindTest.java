package com.mijia.devicesim.voice;

import com.mijia.devicesim.logic.ImportKind;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 09:05:00 +08:00
 *
 * <p>「全部导入」靠内容判类型：判错就会把 JSON 当 CSV 去逐行比对。放 voice 包而不是 logic 包，
 * 是因为 CI 的 compileLogicTest 只编 logic 且 classpath 为空，带 junit 的测试放进去会 build failure。
 */
public class ImportKindTest {

    @Test
    public void jsonWithRules() {
        assertEquals(ImportKind.Kind.VOICE_JSON,
                ImportKind.of("{\"version\":1,\"rules\":[{\"phrase\":\"开灯\"}]}"));
    }

    @Test
    public void jsonWithBomAndLeadingSpace() {
        assertEquals(ImportKind.Kind.VOICE_JSON,
                ImportKind.of("\uFEFF   \n{\"rules\":[]}"));
    }

    @Test
    public void jsonWithoutRulesIsStillJson() {
        // 是 JSON 对象就算指令表这一路，缺 rules 由后续校验报「文件里没有 rules 字段」
        assertEquals(ImportKind.Kind.VOICE_JSON, ImportKind.of("{\"a\":1}"));
    }

    @Test
    public void csvWithChineseHeader() {
        assertEquals(ImportKind.Kind.CSV, ImportKind.of("口令,服务,HA实体,参数,本地转发\r\n开灯,light.turn_on,light.a,,"));
    }

    @Test
    public void csvWithBom() {
        assertEquals(ImportKind.Kind.CSV, ImportKind.of("\uFEFF口令,服务,HA实体,参数,本地转发"));
    }

    @Test
    public void csvWithEnglishHeader() {
        assertEquals(ImportKind.Kind.CSV, ImportKind.of("phrase,service,entityId,payload,localForward"));
    }

    @Test
    public void plainTextIsUnknown() {
        assertEquals(ImportKind.Kind.UNKNOWN, ImportKind.of("这是一段说明，没有表头也没有花括号"));
    }

    @Test
    public void emptyIsUnknown() {
        assertEquals(ImportKind.Kind.UNKNOWN, ImportKind.of(null));
        assertEquals(ImportKind.Kind.UNKNOWN, ImportKind.of("   \n\t "));
        assertEquals(ImportKind.Kind.UNKNOWN, ImportKind.of("\uFEFF"));
    }

    @Test
    public void headerWithoutSeparatorIsNotCsv() {
        assertEquals(ImportKind.Kind.UNKNOWN, ImportKind.of("口令 服务 实体"));
    }
}
