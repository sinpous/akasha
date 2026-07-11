package dev.akasha.core.common

data class RedactionOptions(val redactLikelyNames: Boolean = false)

/** Deterministic personal-data redaction used at both upload and persistence boundaries. */
class TextRedactor(private val options: RedactionOptions = RedactionOptions()) {
    fun redact(value: String): String {
        var result = value
        RULES.forEach { rule -> result = rule.pattern.replace(result, rule.replacement) }
        if (options.redactLikelyNames) {
            result = LABELED_CHINESE_NAME.replace(result, "$1[NAME]")
            result = LIKELY_CHINESE_NAME.replace(result, "[NAME]")
        }
        return result
    }

    private data class Rule(val pattern: Regex, val replacement: String)

    private companion object {
        val RULES = listOf(
            Rule(Regex("(?i)(?<![\\w.+-])[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}(?![\\w.-])"), "[EMAIL]"),
            Rule(Regex("(?<!\\d)(?:\\+?86[- ]?)?1[3-9]\\d{9}(?!\\d)"), "[PHONE]"),
            Rule(Regex("(?<!\\d)\\d{6}(?:18|19|20)\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])\\d{3}[0-9Xx](?!\\d)"), "[ID]"),
            Rule(Regex("(?<!\\d)(?:\\d[ -]?){15,18}\\d(?!\\d)"), "[BANK_CARD]"),
            Rule(Regex("(?i)(订单(?:号)?|order(?:[ _-]?(?:id|no))?)\\s*[:：#]?\\s*[A-Z0-9_-]{6,}"), "$1 [ORDER_ID]"),
        )
        val LIKELY_CHINESE_NAME = Regex("(?<![\\p{IsHan}])(?:赵|钱|孙|李|周|吴|郑|王|冯|陈|褚|卫|蒋|沈|韩|杨|朱|秦|尤|许|何|吕|施|张|孔|曹|严|华|金|魏|陶|姜|谢|邹|喻|柏|水|窦|章|云|苏|潘|葛|奚|范|彭|郎|鲁|韦|昌|马|苗|凤|花|方|俞|任|袁|柳|唐|罗|薛|伍|余|米|贝|姚|孟|顾|尹|江|钟|徐|邱|骆|高|夏|蔡|田|樊|胡|凌|霍|虞|万|支|柯|管|卢|莫|经|房|裘|缪|干|解|应|宗|丁|宣|贲|邓|郁|单|杭|洪|包|诸|左|石|崔|吉|龚|程|嵇|邢|裴|陆|荣|翁|荀|羊|於|惠|甄|曲|封|芮|羿|储|靳|汲|邴|糜|松|井|段|富|巫|乌|焦|巴|弓|牧|隗|山|谷|车|侯|宓|蓬|全|郗|班|仰|秋|仲|伊|宫|宁|仇|栾|暴|甘|钭|厉|戎|祖|武|符|刘|景|詹|束|龙|叶|幸|司|郜|黎|蓟|薄|印|宿|白|怀|蒲|台|从|鄂|索|咸|籍|赖|卓|蔺|屠|蒙|池|乔|阴|胥|能|苍|双|闻|莘|党|翟|谭|贡|劳|逄|姬|申|扶|堵|冉|宰|郦|雍|却|璩|桑|桂|濮|牛|寿|通|边|扈|燕|冀|郏|浦|尚|农|温|别|庄|晏|柴|瞿|阎|充|慕|连|茹|习|宦|艾|鱼|容|向|古|易|慎|戈|廖|庾|终|暨|居|衡|步|都|耿|满|弘|匡|国|文|寇|广|禄|阙|东|欧|殳|沃|利|蔚|越|夔|隆|师|巩|厍|聂|晁|勾|敖|融|冷|訾|辛|阚|那|简|饶|空|曾|毋|沙|乜|养|鞠|须|丰|巢|关|蒯|相|查|后|荆|红|游|竺|权|逯|盖|益|桓|公)[\\p{IsHan}]{1,2}(?![\\p{IsHan}])")
        val LABELED_CHINESE_NAME = Regex("((?:姓名|联系人)\\s*[:：]?\\s*)(?:赵|钱|孙|李|周|吴|郑|王|冯|陈|蒋|沈|韩|杨|朱|张|刘|徐|陈|黄|胡|高|林|何|郭|马|罗|梁|宋|郑|谢|唐|韩|曹|许|邓|萧|冯|曾|程|蔡|彭|潘|袁|于|董|余|苏|叶|吕|魏|蒋|田|杜|丁|沈|姜|范|江|傅|钟|卢|汪|戴|崔|任|陆|廖|姚|方|金|邱|夏|谭|韦|贾|邹|石|熊|孟|秦|阎|薛|侯|雷|白|龙|段|郝|孔|邵|史|毛|常|万|顾|赖|武|康|贺|严|尹|钱|施|牛|洪|龚)[\\p{IsHan}]{1,2}")
    }
}
