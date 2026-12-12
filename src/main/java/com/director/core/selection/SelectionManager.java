package com.director.core.selection;

import com.director.client.renderer.SelectionRenderer;
import com.director.client.renderer.ToolPreviewManager;
import com.director.core.selection.tools.FaceHandleManager;
import com.director.core.selection.tools.ClickSelectTool;
import com.director.core.selection.tools.boxselecttool.BoxSelectTool;
import com.director.core.selection.events.*;
import com.director.core.selection.block_filters.BlockFilter;
import com.director.core.selection.block_filters.BlockFilterPipeline;
import com.director.core.selection.block_filters.BlockFilterPresetManager;
import com.director.core.selection.block_filters.BlockFilters;
import com.director.core.selection.block_filters.BlockFilterRegistry;
import com.director.core.selection.block_filters.FilterIds;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.world.World;
import com.director.client.gizmo.Axis;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.function.Consumer;

/**
 * 管理世界方块选区、当前选择工具及其生命周期。
 * 面板中对象的选中状态由 {@link com.director.ui.selection.SelectionManager} 管理。
 * 容器多选由 {@link com.director.core.container.ContainerManager} 管理。
 */
public class SelectionManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(SelectionManager.class);
    private static SelectionManager INSTANCE;

    private SelectionTool currentTool;
    private final SelectionRegistry registry = new SelectionRegistry();
    private final List<Consumer<SelectionState>> selectionChangeListeners = new ArrayList<>();
    
    /** 闂傚倸鍊搁崐鎼佸磹妞嬪孩顐介柨鐔哄Т绾惧鏌涢弴銊ョ€柛銉墻閺佸秵绻濇繛鎯т壕闂佺粯甯掗敃銉╁Φ閸曨垰鍐€妞ゆ劦婢€濞岊亪姊洪幎鑺ユ暠闁绘濞€瀵鈽夐姀鐘靛姶闂佸憡鍔楅崑鎾绘偩閻戣姤鈷?*/
    private final SelectionSet selectionSet = new SelectionSet();

    /** 闂傚倸鍊搁崐鐑芥嚄閸洍鈧箓宕奸姀鈥冲簥闂佸綊鍋婇崹顒佺閻熼偊鐔嗛柤鎼佹涧婵牊銇勯妷銉含闁哄苯绉瑰畷顐﹀礋椤掆偓濞呫倕顪冮妶鍐ㄥ姎闁绘鎹囧濠氬即閿涘嫮鏉告繝鐢靛仦閸庤櫕绂嶉崜褉鍋撶憴鍕婵炲眰鍊楃槐鐐哄礋椤栨稈鎷绘繛杈剧到閹芥粎绮斿ú顏呯厸闁逞屽墯濞煎繘鍩為幆褌澹曠紓浣诡殕缁嬫垹鈧凹鍘奸埢宥夋偐瀹曞洨鐦堟繝鐢靛Т閸婄粯鏅堕弴銏＄參闁告劦浜滈弸娑㈡煛鐏炲墽娲寸€殿喗鎸虫俊鎼佸Ψ閵夈儺鍔€闂傚倷绀侀幉锟犲春閸愵喖纾婚柟鍓х帛閳锋帒霉閿濆牊顥夐柛姘秺閺屾稓鈧綆鍋嗛埥澶愭懚閻愮繝绻嗛柕鍫濆€告禍楣冩⒑鐎圭媭鍤欑紒澶婄秺閻涱噣骞掗幊铏⒐閹峰懐鎲撮崟顓炲缓闂傚倸鍊风粈浣圭珶婵犲洤纾婚柛鈩冪☉缁愭骞栧ǎ顒€濡搁柍褜鍓欓崐鍨嚕婵犳艾唯闁挎梹鍎抽獮鎰版⒒娴ｇ顥忛柛瀣噽閹广垹顓奸崨鍌滃枛閸┾偓妞ゆ帒瀚埛鎴︽⒑椤愩倕浠滈柤娲诲灡閺呭爼顢欐慨鎰盎闂佹寧妫佸Λ鍕夌€ｎ喗鐓冪憸婊堝礈濮樿泛浼犻幖娣妼缁€澶屸偓鍏夊亾闁告洖鐏氶弲鈺呮椤愩垺澶勭紒瀣灥閺侇噣姊绘笟鈧褔藝椤撱垹纾块弶鍫氭櫆椤愯姤銇勯弴妤€浜惧┑顔硷龚濞咃絿鍒掑▎鎴炲磯闁靛ě灞芥暪闂佽姘﹂～澶娒洪敃鍌氱闁绘棁鍋愬畵渚€鏌涢幇闈涙灈缂佺姴顭烽幃妤€鈽夊▍顓т邯椤㈡捇骞樼紒妯煎幗闂佺粯锚閸樻牠鎳滈鍫熺厱闁哄倽娉曟晥閻庢鍠栭悿鍥╃不濞戞ǚ妲堟繛鍡樺灥瀵櫕绻濋悽闈涗沪闁搞劎鍘ч埢宥夊即閻橆偄浜?*/
    private final FaceHandleManager faceHandleManager = FaceHandleManager.SHARED;

    // ===== 闂傚倸鍊搁崐鎼佸磹閹间礁纾归柟闂寸劍閸嬪鏌涢弴銊ョ仩闁搞劌鍊块弻褑绠涢幘鍐茶緟闂佺顑嗛幐鎼侊綖濠靛鏁嗗璺猴工婢瑰孩淇婇妶鍥ラ柛瀣〒閹广垹顫滈埀顒勭嵁閹邦厾绡€闁告劑鍔庣粣鐐烘煟韫囨洖浠ч柛瀣尵濞嗐垺瀵肩€涙ǚ鎷绘繛杈剧到閹诧繝骞嗛崼銉︾厱闁绘洑绀佹禍浼存煙椤斿搫鍔滅紒杞扮矙楠炴牠鎮欓埡浣峰闂佺鐬奸崑娑㈡偂濞戙垺鐓曢柟鑸妽濞呭懘鏌＄€ｎ亜鈧灝顫忓ú顏勭闁圭粯甯婄花鎾⒑閹肩偛濡兼繝鈧柆宥嗗仭鐟滄柨顫?(v4.9) =====
    private Box activeResizeBaseBounds = null;
    private Box activeResizePreviewBounds = null;
    private Integer activeResizeFaceIndex = null;
    private double activeResizeOffset = 0.0;

    // ===== BOUNDS Gizmo闂傚倸鍊搁崐鐑芥倿閿旈敮鍋撶粭娑樻噽閻瑩鏌熸潏楣冩闁稿顑夐悡顐﹀炊瑜庨幑锝夋煛閸曨偄鈧灝顫忕紒妯诲闁告稑锕ら弳鍫ユ⒑閸濆嫮鐒跨紓宥勭閻ｅ嘲鈹戦崱娆愭畷闂侀€炲苯澧撮柛鈹惧亾濡炪倖宸婚崑鎾绘煟韫囨柨鍝洪柡浣稿暣婵偓闁绘ê鐏氬▓楣冩⒑閸涘﹥灏悹浣圭叀瀹曟垿骞樼紒姗嗘濠电偞鍨堕悷銉╁汲閸垻纾奸柛鎾楀棙顎楁繛瀛樼矤娴滎亜顕ｆ繝姘╅柕澶堝灪椤秴鈹戦绛嬫當婵☆偅鐟ч悷褔姊婚崒娆戝妽闁活亜缍婂畷鎰板即閻橆偄浜炬慨姗嗗幗缁跺弶銇勯弴顏嗙М妞ゃ垺宀搁崺鈧い鎺嗗亾闁伙綁鏀辩缓鐣岀矙閸喖绁梻渚€娼ч…顓㈡⒔閸曨垼鏁囬柛褎顨嗛埛鎴︽煠婵劕鈧洟寮搁幋锔界厽闁绘梹娼欓崝锕傛煙椤斻劌妫涢悿鈧梺鍝勫暊閸嬫捇鏌涘▎蹇曠闁哄瞼鍠栧鑽も偓闈涘濡差喚绱?=====
    private Box activeBoundsGizmoMovePreviewBounds = null;

    // 闂備浇宕甸崰鎰垝鎼淬垺娅犳俊銈呮噹缁犳煡鏌涢妷顔煎闁绘帒鐏氶妵鍕箳閸℃ぞ澹曟俊鐐€х€靛矂宕归搹顐ゎ洸闁归棿绶￠弫宥嗙箾閹寸偛鐒归柡瀣墪椤啴濡堕崱妯烘殫闂佸摜濮甸幐鎼侊綖韫囨柣鍋呴柛鎰ㄦ櫇閸樻悂姊洪崜鎻掍簼缂佽绉磋灒闁逞屽墮閳规垿鎮欑喊妯诲珱婵炲瓨绮庨崑鐔煎礆閹烘埈娼╅柤鎼佹涧閳ь剛绮穱濠囶敍濮橆剚鍊梺浼欑畱椤嘲顫忓ú顏勪紶闁告洦鍋€閸嬫挻绻濆顒傜枃闂佸湱鍋撻崜姘舵倿娴犲鐓ラ柣鏂挎惈瀛濈紓渚囧亜缁夊綊骞冪憴鍕闁告稑锕ㄧ涵鈧紓鍌欒閸嬫挸顭跨捄琛″鐟滅増甯楅崑鎰版煠绾板崬鍔柨娑樺绾捐偐绱撴担濮戭亪宕ú顏呯厵妞ゆ棁妫勯崝銈夋煃鐠囨煡鍙勬鐐叉喘椤㈡ê鈹戦崼婵堫偧闂傚倷绀侀幖顐λ囬锕€鐤炬繝濠傜墕閸ㄥ倻鈧娲栧ú銊╁础濮樿埖鐓涘璺侯儏閻忓秹鏌＄€ｎ亪鍙勯柡灞界Ч婵＄兘濡烽妷锔界槪闂佽崵濮冲ù鍥╀焊濞嗘垶顫曢柟鎹愵嚙绾惧吋绻涢幋鐐跺闁冲嘲锕︾槐鎾寸瑹閳ь剟路閸岀偛纾诲┑鐘叉搐缁犳岸鏌涢幇闈涙灈缂佲偓鐎ｎ偁浜滈柟鎵虫櫅閻忣喗淇婇娆戠獢婵﹥妞介獮鏍倷閹绘帒顫撴俊鐐€栧ú锕傚储閼测晛寮?
    private Box emptySelectionBounds = null;
    
    /** 婵犵數濮烽弫鎼佸磻濞戙垺鍋ら柕濞у啫鐏婇悗鍏夊亾闁告洖鐏氶弲鐐烘⒑閸涘﹥澶勯柛瀣у亾闂佸搫顑呴柊锝夊蓟閺囷紕鐤€濠电偞鍎虫禍鍓р偓瑙勬礀濞层劑鎮伴鈧缁樻媴閸涘﹤鏆堝┑鐐额嚋缁犳挸鐣烽姀锛勵浄閻庯綆浜為敍娆撴⒑缂佹ê濮夐柛搴涘€濋幃?*/
    private SelectionToolEventProcessor eventProcessor;
    
    // ================================
    // 濠电姷顣藉Σ鍛村磻閹捐泛绶ゅù鐘差儏閼?闂傚倸鍊峰ù鍥敋瑜庨〃銉х矙閸柭も偓鍧楁⒑椤掆偓缁夊澹曟繝姘厽闁归偊鍓氶埢鏇熺箾閹炬剚鐓奸柡灞剧〒娴狅箓骞嗚閺嬫瑧绱撴担鐟版暰缂傚秳绶氬璇测槈閵忕姴宓嗛梺闈涱焾閸庢煡鎮甸灏栨斀闁绘劖褰冮幃鎴炰繆椤愩垹鏆ｇ€殿喛顕ч埥澶婎潨閸℃ê鍏婃俊鐐€栫敮濠囨倿閿曞倸绠柛妤冨剱濞撳鏌曢崼婵囶棞缂佹う鍥ㄧ厱閻庯絻鍔岄埀顒佺箓椤曪絿绱掑Ο鑲╃槇闂佺琚崐鏇㈠箖閹达附鈷戦柟鑲╁仜閸旀鏌￠崨顔剧煉闁?(v3.1)
    // ================================
    
    /** 闂傚倸鍊搁崐椋庣矆娓氣偓楠炴牠顢曢妶鍌氫壕婵ê宕崢瀵糕偓瑙勬礉椤鈧潧銈稿鍫曞箣閻樺灚姣庢繝鐢靛仦閹稿宕洪崘顔肩；闁瑰墽绮悡娆撴煣韫囷絽浜炴繛鎻掔摠閵囧嫰濮€閳╁喚妫冮悗瑙勬礈閸犳牠銆侀弴鐑嗗悑闁糕檧鏅滈悿渚€姊洪崫鍕効缂佺粯绻傞悾鐑芥偄绾拌鲸鏅濋梺鍐茬亪閺呮粎鈧灚鐗犲缁樼瑹閳ь剙顭囪鐓ら柨鏃€鍎抽弸鍫⑩偓骞垮劚椤︿即寮查鍕厵闁绘鐗婄欢鑼磼閳ь剛鈧綆鍋佹禍婊堟煛閸モ晛浠﹂柛锝堟缁辨挸顓奸崨鏉款伃闂?*/
    private boolean autoPreviewEnabled = true;
    
    /** 闂傚倸鍊搁崐鐑芥嚄閸洍鈧箓宕奸姀鈥冲簥闂佸壊鍋侀崕杈╃矆婢跺备鍋撻崗澶婁壕闂佸憡娲﹂崜娆撳礈閸愬樊娓婚柕鍫濇缁楀倿鏌ｉ幒鐐烘缂佸倸绉规俊鑸靛緞鐎ｎ剙骞堥梻渚€娼ч¨鈧紒鑼跺Г娣囧﹪鎸婃径鍡樻杸濡炪倖鏌ㄩ幖顐︽倶椤斿墽纾奸弶鍫涘妼濞搭噣鏌熼鍛偗鐎规洏鍔戦、娑橆煥閸涱噮娼撳┑鐘垫暩閸嬫盯鎮洪妸褍鍨濋柟鎯у娑撳秹鏌″搴″箹闁哄鑳堕埀顒€绠嶉崕閬嵥囬鐐寸厑闁搞儯鍔庣弧鈧梻鍌氱墛缁嬫帡藟閳╁啨浜滈柡鍌涱儥濡偓濠?SelectionFilterPanel 闂傚倸鍊搁崐鎼佸磹閻戣姤鍊块柨鏇楀亾妞ゎ厼鐏濊灒闁兼祴鏅濋悡瀣⒑閸撴彃浜濇繛鍙夛耿瀹曟垿顢旈崼鐔哄幈闂佹枼鏅涢崯浼村煀閺囥垺鐓涢柛婊€绀佹晶顔姐亜椤撶偞鍋ラ柟铏矒閹粙鎮欓崗澶婁壕闁圭儤鎼╁▓浠嬫煟閹板吀绨婚柣蹇婃櫆閵囧嫰顢曢敐搴㈢暥闂佸疇妫勯ˇ顖炲煝鎼粹垾鐔兼偂鎼粹寬顏勨攽閿涘嫬浜奸柛濠冪墵楠炴劙骞栨担娴嬪亾閿曗偓閻ｏ繝鏌囬敃鈧▓銊︾箾閺夋垵鎮戞繛鍏肩懅缁顫濇潏銊ユ瀾闂婎偄娲﹀ú姗€宕楀鍫熺厓鐟滄粓宕滈悢濂夋綎婵炲樊浜滃婵嗏攽閻樻彃鏆婇柟椋庣帛缁绘繂鈻撻崹顔界亶闂佸湱顭堥崯鍧楁偩?exclude_air闂傚倸鍊搁崐鐑芥倿閿旈敮鍋撶粭娑樻噽閻瑩鏌熺€电浠ч梻鍕閺岋繝宕橀妸銉㈠亾閼姐倗涓嶉柡鍌涱儥閻斿棝鏌ら幖浣规锭濠殿喖娲ㄧ槐鎺楀焵椤掑嫬绀冩い蹇庣娴滅偓顨ラ悙鑼虎闁告梹纰嶇换娑氭嫚瑜忛悾鐢碘偓娈垮枛閻ゅ洨绮诲☉妯锋婵炲棙鍨电敮楣冩⒒娴ｈ櫣銆婇柛鎾寸箞閵嗗啴宕奸妷锕€鈧爼姊洪鈧粔鐢告偂閸愵喗鍋℃繛鍡楃箰椤忣偄顭胯娴滎剛妲愰幒妤婃晩缁炬媽浜崥瀣⒑鏉炴壆鍔嶉柟鐟版喘楠炲啴鍩￠崨顓狀攨闂佺粯鍨靛Λ娆撍?闂傚倸鍊搁崐鎼佲€﹂鍕；闁告洦鍊嬪ú顏勎╅柍杞拌兌閺屟冾渻閵堝棗濮х紒鐘冲灥鏁堥柡灞诲劜閻撴瑩姊洪銊х暠闁哄鍊濋弻锝夘敇閻斿嘲鎽甸梺鍝勭焿缂嶄線鐛€ｎ喗鍊婚柛鈩冪懃婵儤绻濆▓鍨珯缂佹彃澧介崚鎺楀箻鐠囪尪鎽曢梺鍝勬储閸ㄥ綊鐛姀鈥茬箚闁靛牆鎳庨弫顏嗘喐鎼达絾宕叉繛鎴欏灩闁卞洦銇勯幒鎴濃偓鎼佸春鐏炵瓔娓婚柕鍫濇缁岃法绱撳浣镐壕缂傚倷鑳舵慨鐢电矙閹达讣缍栨繝闈涱儏缁€鍌炴煠濞村娅囬崯鎼佹⒒閸屾艾鈧绮堟笟鈧獮澶愭晬閸曨剚娈板┑掳鍊曢幊蹇涘磻閿熺姵鐓ユ繝闈涙－濡叉悂鏌?*/
    private final BlockFilterPipeline globalPipeline = createInitialPipeline();

    private static BlockFilterPipeline createInitialPipeline() {
        var p = BlockFilterPresetManager.getPreset(FilterIds.PRESET_DEFAULT);
        if (p != null && !p.isEmpty()) return p;
        BlockFilter f = BlockFilterRegistry.getFilter(FilterIds.EXCLUDE_AIR);
        return new BlockFilterPipeline().add(f != null ? f : BlockFilters.nonAir());
    }

    private SelectionManager() {
        registerDefaultTools();
        // 闂傚倷娴囬褍霉閻戣棄纾婚柨婵嗩槸绾惧綊鏌″搴″箹缁炬儳娼￠弻銈吤圭€ｎ偅鐝曢悗瑙勬礀瀵墎鎹㈠┑鍥╃瘈闁稿本绮岄。铏圭磽娴ｆ彃浜鹃梺绯曞墲椤洨寮ч埀顒勬⒒閸屾氨澧涚紒瀣浮閺佸秴顓奸崱娆戭啎闂佺绻掗埛鍫濃枔濠婂牊鐓涢悘鐐插⒔濞插鈧鍠曠划娆愪繆濮濆矈妲婚梺鎰佷簻婢у海妲愰幘瀛樺闂傚牊绋戞儫闂備礁鎲￠弻銊х矓閸撲礁鍨濋悗锝庡枛缁犳娊鏌￠崘锝呬壕閻庤娲栭ˇ顖炲Υ閹烘埈娼╅柣鎾虫捣娴狀參鎮跺锝嗘珚婵﹦绮幏鍛存寠婢跺﹥鍎梻浣侯焾椤戝棛绮欓幋锝囦罕婵犲痉鏉库偓鎰板磻閹剧粯鐓冮悹鍥皺鏁堝Δ鐘靛仦鐢帟鐏冩繛杈剧秬椤鎮甸锔界厽閹肩补鈧啿杈呴梺绋款儐閹瑰洭寮诲☉銏犲嵆闁靛鍊楅弫鏍磽娴ｄ粙鍝虹€光偓缁嬫娼栭柧蹇撴贡閻瑩鎮归幁鎺戝妞ゆ柨娲ㄧ槐鎾存媴閸撳弶效闂佺懓鎲℃繛濠囨偘椤曗偓瀹曞崬螣閼测晝妲囬梻浣规偠閸庮垶宕濈仦鍓ь浄闁靛繒濯〒濠氭煏閸繃顥犲褜鍓熼弻锝夋偄濠靛棙鍣洪悗姘煼閺屽秹宕崟顒€娅ら梺?
        this.eventProcessor = null;
    }

    public static void initialize() {
        if (INSTANCE != null) {
            return;
        }
        synchronized (SelectionManager.class) {
            if (INSTANCE == null) {
                INSTANCE = new SelectionManager();
            }
        }
    }

    /**
     * @throws IllegalStateException 若尚未初始化
     * @deprecated 新代码请使用 {@link com.director.core.DirectorServices#get()}{@code .selection()}
     */
    @Deprecated
    public static SelectionManager get() {
        if (INSTANCE == null) {
            throw new IllegalStateException(
                    "[SelectionManager] Not initialized — call DirectorServices.initialize() during mod startup");
        }
        return INSTANCE;
    }

    /** @deprecated 请使用 {@link com.director.core.DirectorServices#get()}{@code .selection()} */
    @Deprecated
    public static SelectionManager getInstance() {
        return get();
    }

    /** 供 {@link com.director.core.DirectorServices} 启动装配；业务代码请用 {@link com.director.core.DirectorServices#get()}{@code .selection()}。 */
    @ApiStatus.Internal
    public static SelectionManager requireInitialized() {
        if (INSTANCE == null) {
            throw new IllegalStateException(
                    "[SelectionManager] Not initialized — call DirectorServices.initialize() during mod startup");
        }
        return INSTANCE;
    }
    
    /**
     * 闂傚倷娴囬褍霉閻戣棄纾婚柨婵嗩槸绾惧綊鏌″搴″箹缁炬儳娼￠弻銈吤圭€ｎ偅鐝曢悗瑙勬礀瀵墎鎹㈠┑鍥╃瘈闁稿本绮岄。铏圭磽娴ｆ彃浜鹃梺绯曞墲椤洨寮ч埀顒勬⒒閸屾氨澧涚紒瀣浮閺佸秴顓奸崱娆戭啎闂佺绻掗埛鍫濃枔濠婂牊鐓涢悘鐐插⒔濞插鈧鍠曠划娆愪繆濮濆矈妲婚梺鎰佷簻婢у海妲愰幘瀛樺闂傚牊绋戞儫闂備礁鎲￠弻銊х矓閸撲礁鍨濋悗锝庡枛缁犳娊鏌￠崘锝呬壕閻庤娲栭ˇ顖炲Υ閹烘埈娼╅柣鎾虫捣娴狀參鎮跺锝嗘珚婵﹦绮幏鍛存寠婢跺﹥鍎梻浣侯焾椤戝棛绮欓幋锝囦罕婵犲痉鏉库偓鎰板磻閹剧粯鐓?
     */
    private SelectionToolEventProcessor getEventProcessorInternal() {
        if (eventProcessor == null) {
            eventProcessor = new SelectionToolEventProcessor();
        }
        return eventProcessor;
    }

    /**
     * 濠电姷鏁告慨鐑藉极閹间礁纾绘繛鎴旀嚍閸ヮ剦鏁囬柕蹇曞Х椤︻噣鎮楅崗澶婁壕闂佸憡娲﹂崑澶愬春閻愮儤鈷戦柛蹇涙？閼割亪鏌涙惔鈩冩儓闁靛棙甯￠幊婊堝礂閸濄儳鐣炬俊鐐€栭悧妤佺瑹濡ゅ懎纾块柕澶嗘櫆閻撴洘鎱ㄥ鍡楀鐎瑰憡绻堥弻宥堫檨闁告挻绻堥敐鐐村緞閹邦剛鐣洪梺鍓插亝濞叉牜澹曢崸妤佲拺妞ゆ巻鍋撶紒澶嬫尦閹?
     */
    private void registerDefaultTools() {
        // 闂傚倸鍊搁崐鐑芥嚄閸撲焦鍏滈柛顐ｆ礀閻ら箖鏌ｉ幇顓犮偞闁哄绉归弻銊モ攽閸♀晜肖闂侀€炲苯鍘哥紒鑸佃壘閻ｇ兘濡搁埡濠冩櫍閻熸粌绉瑰鏌ユ偐缂佹ǚ鎷洪梻鍌氱墛娓氭危閸洘鐓曢幖绮光偓瀹犲煘濡?
        registry.register(new com.director.core.selection.tools.ClickSelectTool());
        registry.register(new com.director.core.selection.tools.magicwandtool.MagicWandTool());
        
        // 婵犵數濮撮惀澶愬级鎼存挸浜鹃柡鍥ュ灩绾惧湱鎲搁悧鍫濆潑闁逞屽墾缁犳挸鐣烽崼鏇椻偓锕傚箣閻戝棗鏅梻鍌欑劍閹爼宕曞鍛勃闁兼亽鍎查悵姘舵⒒閸屾瑧绐旀繛浣冲泚鍥敇閵忕姷锛熼梺鍛婎殘閸庢劙宕?
        registry.register(new com.director.core.selection.tools.faceselecttool.FaceSelectTool());
        // 闂傚倸鍊搁崐椋庣矆娓氣偓楠炲鏁撻悩鎻掔€柣鐔哥懃鐎氼參宕ｈ箛鏇楀亾鐟欏嫭绀€婵炲眰鍔庣划鍫熺節閸曘劌浜炬鐐茬仢閸旀碍銇勯敂鍨祮闁诡喚鍋熼幏鐘差啅椤旀儳鏁搁梺鑽ゅЬ濡椼劎鎷冮敃鍌氱？闊洦鏌ｆ禍婊堢叓閸パ屽剰闁告柣鍊濋弻宥堫檨闁告挻绻堥敐鐐村緞閹邦剛鐣洪梺鍓插亝濞叉牜澹曢崸妤佲拺妞ゆ巻鍋撶紒澶嬫尦閹苯螖閸涱喚鍘卞銈庡幗閸ㄩ潧鈻嶅鈧弻娑㈡偄闁垮娈楅梺鍝勭灱閸犳挾妲愰幒鎳崇喖鎼归崷顓熷殐闂傚倷鑳堕…鍫モ€﹂崼銉ョ９闁哄稁鍘归埀顒€鍟存俊鐑藉煛閸屾埃鍋撻悜鑺ョ厾闁告縿鍎查弳鈺呮煏閸℃ê濮嶆慨濠呮閸栨牠寮撮悢鍝ュ絽闂備焦妞块崢濂稿磹閹间焦鍋╃€瑰嫰鍋婂鈺呮煠閹间焦娑ч柍褜鍓欓…鐑藉箖瀹勬壋鏋庢繛鍡樺灥閸╁本绻涚€涙鐭嬮柛搴㈠▕閳ワ妇鎹勯妸锕€纾梺缁樿壘閻°劑銆傞懖鈺冪＝濞达絿鎳撻弫鍓х磽瀹ュ嫮绐旂€殿喛顕ч埥澶婎煥閸涱垱婢戞繝娈垮枟閿曗晠宕ｉ埀顒勬煕濮橆剙鈧灝顫忓ú顏呭亗閹艰揪绲肩划鐢告⒑閹肩偛濡兼繛灏栤偓鎰佸殨妞ゆ劑鍩勯崥瀣煕閵夘垶妾柛鏇炲暣濮婃椽宕楅懖鈹垮仦闂佸搫鎳忕换鍫ョ嵁婢跺簺浜归柟鐑樻尨閹锋椽姊洪崨濠勨槈闁挎洏鍊栭幈銊╁炊閳哄啰锛滄繝銏ｆ硾椤戝棛绱為幋锔界厽闁挎繂娲ら崢鎾煙椤斿搫鐏茬€规洘顨婇幃鈩冩償濠靛洦绶氭繝纰夌磿閸嬫垿宕愰弽顐ｆ殰濠电姴娲﹂崐鍧楁煥閺囩偛鈧效閺屻儲鐓曟い鎰Т閸旀粓鏌?
        // registry.register(new com.director.core.selection.tools.geometry.GeometrySelectTool());
        registry.register(new com.director.core.selection.tools.brushselecttool.BrushSelectTool());
        registry.register(new com.director.core.selection.tools.lassoselecttool.LassoSelectTool());
        
        // 婵犵數濮烽弫鍛婃叏娴兼潙鍨傚┑鍌滎焾閺勩儵鏌″搴′簻闁哄鐗忛埀顒€绠嶉崕閬嶆偋閸℃稑姹查柣鎰劋閻撶喖骞栧ǎ顒€鐒洪柛鐔风箻閺屾盯鎮╁畷鍥р拡闂佺懓绠嶉崹褰掞綖濠婂牆鐒垫い鎺戝閺勩儵鏌嶈閸撴岸濡甸崟顖氱闁糕剝銇炴竟鏇熶繆閻愵亜鈧囨⒔閸曨剛鐝堕柛鈩冪☉閻掑灚銇勯幒宥囶槮闁瑰吋鎮傞弻娑㈠棘鐠恒劎鍔銈冨灪閻熴劎绮诲☉妯锋婵☆垱鍤庨崝鎴﹀蓟閺囩喎绶為柛顐ｇ箓婵海绱?
        registry.register(new com.director.core.selection.tools.boxselecttool.BoxSelectTool());
        registry.register(new com.director.core.selection.tools.LineSelectTool());
        registry.register(new com.director.core.selection.tools.ContainerCullTool());
        
        LOGGER.info("[SelectionManager] Registered {} selection tools", registry.size());
    }

    /**
     * 闂傚倸鍊峰ù鍥х暦閸偅鍙忕€规洖娲ㄩ惌鍡椕归敐鍫綈婵炲懐濮撮湁闁绘ê妯婇崕鎰版煕鐎ｅ吀閭柡灞剧洴閸╁嫰宕橀妸锔藉劎濠电偛鐡ㄧ划宀€绱炴繝鍥ц摕闁绘梻鍘х粻姘辨喐瀹ュ姹查弶鍫涘妸娴滄粓鏌曢崼婵囧櫤闁革絼绮欓弻宥堫檨闁告挻绻堥敐鐐村緞閹邦剛鐣洪梺鍓插亝濞叉牜澹曢崸妤佲拺妞ゆ巻鍋撶紒澶嬫尦閹?
     */
    public void setCurrentTool(String toolId, World world) {
        SelectionTool tool = registry.getTool(toolId);
        if (tool == null) {
            LOGGER.warn("[SelectionManager] 未知工具: {}", toolId);
            return;
        }

        // String previousToolId = currentTool != null ? currentTool.getId() : null; // 闂傚倸鍊搁崐椋庣矆娓氣偓楠炴牠顢曢埗鑺ョ☉铻栭柛娑卞幘閿涙瑩姊洪懡銈呮灈闁稿锕ら妴鎺撶節濮橆厾鍘遍柣蹇曞仜婢т粙濡撮幒妤佺厓缂備焦蓱閳锋帡鏌嶈閸撴瑧绮诲澶婄？閺夊牃鏂侀崑鎾愁潩閻撳骸鈷嬮梺绯曟杺閸ㄨ偐绮诲☉妯锋婵炲棙鍨甸獮?
        
        // 闂傚倸鍊搁崐鐑芥嚄閸洍鈧箓宕奸妷顔芥櫈闂佺硶鍓濋悷銉╁垂濠靛绠规繛锝庡墮婵″ジ鏌＄€ｂ晝绐旈柡灞炬礋瀹曠厧鈹戦崼婵愭殽濠电偛鐡ㄧ划宀€绱炴繝鍥ц摕闁绘梻鍘х粻姘辨喐瀹ュ姹查弶鍫涘妸娴滄粓鏌曢崼婵囧櫤闁革絼绮欓弻宥堫檨闁告挻绻堥敐鐐村緞閹邦剛鐣洪梺鍓插亝濞叉牜澹曢崸妤佲拺妞ゆ巻鍋撶紒澶嬫尦閹?
        if (currentTool != null) {
            currentTool.onDeactivate(world);
            // 闂傚倸鍊搁崐椋庣矆娓氣偓楠炲鏁撻悩鍐蹭画闂佹寧娲栭崐鎼佸垂閸岀偞鐓熼柕蹇嬪灪閺嗏晠鏌涘Δ浣圭殤闁逞屽墰閹虫挾鈧矮鍗冲畷鎴炵節閸パ呮焾闂佸憡绋戦悺銊╂偂韫囨搩鐔嗛悹楦挎婢ф洟鏌涢弮鈧銊╁焵椤掑倹鏆╁褎顨呰灋闁告劦鍠栭拑鐔哥箾閹寸偛鐒归柛瀣崌閺佹劖鎯旈垾鑼晼闂備焦妞块崢濂告儗閸岀偛钃熼柍鈺佸暞婵挳姊婚崼鐔衡枔闁稿鎹囧浠嬵敃閵堝洨鍔归柣搴＄畭閸庡崬煤閻樿纾婚柟鍓х帛閺呮煡鏌涚仦鍓р姇闁绘繃娲栭—?
            getEventProcessorInternal().processToolDeactivation(currentTool.getId(), world);
        }

        // 闂備浇顕у锕傦綖婢舵劕绠栭柛顐ｆ礀绾惧潡姊洪鈧粔鎾儗濡ゅ懏鐓曠憸搴ㄣ€冮崨顖滅焼闁糕剝绋掗悡鏇㈡煏婢舵稓鍒板┑鈥炽偢楠炴牠寮堕幋顖濆惈闂佸搫鐭夌换婵嗙暦濮椻偓椤㈡﹢鎮欓棃娑樼細缂傚倸鍊烽悞锕傚蓟閵娾斁鈧箓鎮滈挊澶岀暫闂佸壊鍋呭ú鏍嵁閵忊€茬箚闁靛牆鍊告禍楣冩偡濠婂懎顣奸柣鐔村劦濠€浣糕攽閻樿宸ュΔ鐘叉啞缁傚秹鎮ч崼銏㈩啎闂傚倸鍊瑰娆忕暤閸℃﹩娈介柣鎰皺缁犺崵鈧鍠曠划娆愪繆閹间礁唯妞ゆ梹妲掗崐銏ゆ⒒閸屾瑨鍏岀紒顕呭灦閳ワ箓宕奸妷銉︽К闂佸搫绋侀崢濂告倿閸偁浜滈柟杈剧稻绾墎绱掑☉妯肩缂佽鲸甯楀蹇涘Ω瑜忛悿鍕⒑閸濆嫯瀚版俊顐ｇ箓閻ｇ柉銇愰幒婵囨櫓闂佺粯鎸稿锔剧矈閹绢喗鈷戦柤濮愬€曟牎婵炲瓨绮堢划娆忕暦濠靛牅娌柟顖嗗苯娈奸梻浣告贡婢ф顭垮Ο鑲╃焼闁稿瞼鍋為埛鎴︽煕椤垵娅橀柛搴㈠灴閺岋繝宕卞Ο鍏煎櫚闂?
        faceHandleManager.cancelDrag();
        
        // 濠电姷鏁告慨鐑藉极閸涘﹥鍙忛柣鎴濐潟閳ь剙鍊圭粋鎺斺偓锝庝簽閿涙盯姊虹憴鍕姢妞ゆ洦鍘剧划缁樸偅閸愨晝鍘剧紒鐐緲瀹曨剚鏅舵导瀛樺仺妞ゆ牗绋撳ú鎾煛瀹€瀣？濞寸媴绠撳顒勫Χ閸涱剛鐭楀┑锛勫亼閸婃牠寮婚妸褎宕叉俊顖濐唺缁诲棝鏌ｉ幋锝嗩棄閸烆垶姊洪棃娑辨Ф闁稿骸鍟胯灒?
        currentTool = tool;
        currentTool.onActivate(world);
        
        // 闂傚倸鍊搁崐椋庣矆娓氣偓楠炲鏁撻悩鍐蹭画闂佹寧娲栭崐鎼佸垂閸岀偞鐓熼柕蹇嬪灪閺嗏晠鏌涘Δ浣圭殤闁逞屽墰閹虫挾鈧矮鍗冲畷鎴炵節閸パ呮焾闂佸憡绋戦悺銊╂偂韫囨搩鐔嗛悹楦挎婢ф洟鏌涢弮鈧銊╁焵椤掑倹鏆╁褎顨呴～蹇涘捶椤撶喎搴婂┑鐘绘涧閻楀棝寮搁崼鐔剁箚妞ゆ牗绻冮妴鍐熆鐟欏嫭绀冪紒缁樼箞閹粙妫冨☉妤€鎽嬮梺璇茬箰濞存碍绂嶉鍫涒偓浣糕枎閹邦喚鐦堥梺鍛婃处閸犳牕鐨梻鍌欑窔濞佳団€﹂鐔剁箚闁搞儺鍏欓埀?
        getEventProcessorInternal().processToolActivation(toolId, world);

        LOGGER.info("[SelectionManager] 切换到工具: {}", tool.getDisplayName());
    }

    /**
     * Stops the active tool's transient work without discarding the selected tool.
     * Reopening the Director UI can reactivate it through the normal tool lifecycle.
     */
    public void deactivateCurrentTool(World world) {
        SelectionTool tool = currentTool;
        if (tool == null) {
            return;
        }
        try {
            tool.onDeactivate(world);
            getEventProcessorInternal().processToolDeactivation(tool.getId(), world);
        } catch (Exception e) {
            LOGGER.warn("[SelectionManager] 停用当前工具失败: {}", e.getMessage(), e);
        }
    }

    /**
     * 闂傚倸鍊搁崐椋庣矆娓氣偓楠炲鏁嶉崟顒佹闂佸湱鍎ら崵姘洪鍛珖闂侀€炲苯澧撮柟顕€绠栭幃婊堟寠婢跺孩鎲伴梻渚€娼чˇ顓㈠磿閹跺壙鍥敃閿濆嫮绠氬銈嗗姧鐎靛矂寮抽幒妤佺厾闁告劘灏欓崺锝夋煙椤旀儳鍘存鐐达耿瀵剟濡烽敂缁樼秾闂傚倷绀佸﹢閬嶆惞鎼淬劌鍨傞柣妤€鐗忛々鏌ユ煟閹伴潧澧扮紒鐘荤畺閺岀喓鈧數顭堟禒锕傛煙椤栨艾顏╅棁澶嬬節婵犲倸顏柣顓烆儔閹妫冨☉鏍т划濡ょ姷鍋涘ú顓烆嚕閸撲焦宕夋い顓熷灦琚?
     */
    public void switchToNextTool(World world) {
        SelectionTool nextTool = registry.getNextTool(currentTool);
        if (nextTool != null) {
            setCurrentTool(nextTool.getId(), world);
        }
    }

    /**
     * 闂傚倸鍊搁崐椋庣矆娓氣偓楠炲鏁嶉崟顒佹闂佸湱鍎ら崵姘洪鍛珖闂侀€炲苯澧撮柟顕€绠栭幃婊堟寠婢跺孩鎲伴梻渚€娼чˇ顓㈠磿閹跺壙鍥敃閿濆嫮绠氬銈嗗姧鐎靛矂寮抽幒妤佺厾闁告劘灏欓崺锝夋煙椤旀儳鍘存鐐叉喘椤㈡牠鎳為妷顔界秾闂傚倷绀佸﹢閬嶆惞鎼淬劌鍨傞柣妤€鐗忛々鏌ユ煟閹伴潧澧扮紒鐘荤畺閺岀喓鈧數顭堟禒锕傛煙椤栨艾顏╅棁澶嬬節婵犲倸顏柣顓烆儔閹妫冨☉鏍т划濡ょ姷鍋涘ú顓烆嚕閸撲焦宕夋い顓熷灦琚?
     */
    public void switchToPreviousTool(World world) {
        SelectionTool prevTool = registry.getPreviousTool(currentTool);
        if (prevTool != null) {
            setCurrentTool(prevTool.getId(), world);
        }
    }

    /**
     * 闂傚倸鍊搁崐椋庣矆娓氣偓瀹曘儳鈧綆鍠栫壕鍧楁煙閹増顥夐幖鏉戯躬閺屻倝鎳濋幍顔肩墯婵炲瓨绮岀紞濠囧蓟濞戙垹唯妞ゆ梻鍘ч～顏堟⒑缂佹ê绗╂い鏇嗗洠鈧妇鎹勯妸锕€纾梺缁樼濞兼瑦瀵奸幇鐗堚拻闁稿本纰嶉崳娲煥閺囨ê鐏╂い顐㈢箲缁绘繂顫濋鈧懓鍨攽鎺抽崐鎾舵閳ユ緞娑㈡倷閻戞ǚ鎷?
     */
    public SelectionSet getSelectionSet() { 
        return selectionSet; 
    }

    public FaceHandleManager getFaceHandleManager() {
        return faceHandleManager;
    }

    /**
     * 濠电姷鏁告慨鐑藉极閹间礁纾婚柣鎰惈缁犱即鏌熼梻瀵割槮缂佺姷濮垫穱濠囶敍濠靛嫧鍋撻埀顒勬煛鐎ｎ亞效妤犵偞鐗曡彁妞ゆ巻鍋撳┑鈥茬矙閺岋綁骞掗弴銊ユ濡炪値鍙€濞夋洟骞戦崟顖涘仏闁哄鍨崇槐锝夋⒒?
     */
    public void clearSelection() { 
        selectionSet.clear();
        emptySelectionBounds = null;
        
        // 濠电姷顣藉Σ鍛村磻閹捐泛绶ゅù鐘差儏閻ゎ喗銇勯弽顐沪闁?v2.0: 婵犵數濮烽弫鎼佸磻閻樿绠垫い蹇撴缁€濠囨煃瑜滈崜姘辨崲濞戞瑥绶為悗锝庡亞椤︻厾绱撴担鎴掑惈闁稿鍋涢銉╁礋椤栨氨鐤€濡炪倖宸婚崑鎾绘煕閻愵亜濮傛慨濠冩そ瀹曟鎳栭埞鍨沪闂備礁鎼幊蹇曟崲閸愵煈鍤楅柛鏇ㄥ灠缁€瀣亜閺嶃劎鈽夐柍褜鍓欓悘姘辨崲濞戙垹绠ｉ柣鎴濇閻ヮ亜顪冮妶鍛闁绘妫欓、濠囨⒒娴ｄ警鏀伴柟娲讳簽缁骞嬮敃鈧崙鐘层€掑锝呬壕闂佸搫鏈惄顖炪€侀弴銏╂晝闁靛繒濯鍓х磽閸屾瑨顔夐柛瀣尭椤法鎹勯崫鍕垫У闂佺顑嗛幐鎼佸煝閹捐鍨傛い鏃傛櫕娴滎亪姊绘担鍛婅础闁冲嘲鐗撳畷鎴炵節閸屾粍娈鹃梺鍛婄箓鐎氣偓闁哄啠鍋撻柟宄版噽閹即鍩勯崘顏冪胺闂傚倷娴囬褔宕欓悾宀€绀婇柛鈩冪☉绾惧鏌熼悜姗嗘當缁炬崘宕甸幉鍛婃償閿濆棗搴婂┑鐐村灟閸ㄥ湱绮绘繝姘厱闁归偊鍨伴惃鍝勎旈悩鍙夊枠婵﹨娅ｇ槐鎺懳熺拠鑼暡婵＄偑鍊栭崹鐢杆囬鐑嗘晪闁挎繂顦介弫瀣煃瑜滈崜娆撴偩闁垮闄勭紒瀣仢瀹撳棝姊虹紒妯哄闁诡垰鏈粋鎺曨樄婵﹦绮幏鍛村川婵犲啫鍓甸梻浣侯焾閿曘劑锝炴径鎰濠电姴鍟伴々鐑芥倵閿濆懐浠涢柡鍜冪秮濮婃椽宕ㄦ繝鍕窗闂佺姘﹀▍鏇犵矙?
        invalidateRendererCache();
        
        // 闂傚倸鍊搁崐鐑芥嚄閸洖鍌ㄧ憸鏃堝Υ閸愨晜鍎熼柕蹇嬪焺濞茬鈹戦悩璇у伐閻庢凹鍙冨畷锝堢疀濞戞瑧鍘撻柡澶屽仒閸楀啿顬婇悜鑺ョ厓鐟滄粓宕滃杈ㄦ殰闁炽儱纾弳锕傛煏婵炑€鍋撻柛瀣尭閳藉鈻庡Ο鐓庡Ш闁荤喐绮庢晶妤呭垂閼哥數鈹嶅┑鐘叉祩閺佸啴鏌ㄥ┑鍡橆棤闁告埊绻濋弻锝嗘償閵忕姴姣堥梺鎼炲妼閻栧ジ寮幇鐗堝€风€瑰壊鍠栭幃鎴︽⒑閸涘﹦鐭嗛柣鎺炲缁?
        if (autoPreviewEnabled) {
            try {
                ToolPreviewManager.getInstance().clearPreview();
            } catch (Exception e) {
                LOGGER.debug("[SelectionManager] 濠电姷鏁告慨鐑藉极閹间礁纾婚柣鎰惈缁犱即鏌熼梻瀵割槮缂佺姷濮垫穱濠囶敍濠靛嫧鍋撻埀顒勬煛鐎ｎ亞效妤犵偞鐗犻獮鏍敇閻旇櫣鐛х紓鍌欑劍閸炶崵绱炴笟鈧璇测槈閵忕姴宓嗛梺闈涱焾閸庢煡鎮甸灏栨斀闁绘劖褰冮幃鎴炴叏婵犲拋娼愮紒宀冮哺缁绘繈宕戦懞銉︻棃闁糕斁鍋撳銈嗗坊閸嬫捇鎽堕悙缈犵箚闁靛牆鎳忛崳鐟邦浖閸涘瓨鈷戦柣鐔煎亰閸ょ喎鈹戦鐐毄闁逞屽墯閼归箖鈥﹂悜钘夎摕闁哄洨鍠庣欢鐐翠繆椤栨繃顏犲ù鐙€鍨崇槐鎾存媴閹绘帊澹曢梻浣告啞濞诧箓宕归柆宥嗗亗闁哄洨鍠撶粻楣冩煕閳╁啠妫ㄦい蹇撶墛閸婂爼鏌曟径鍡樻珕闁绘挻娲熼悡顐﹀炊閵婏妇鈧ジ鏌熺€电啸闁活厽鐟ラ…璺ㄦ崉娓氼垳鍙曢梺鍛婅壘椤戝寮诲☉妯锋闁告鍋為悘鏇㈡⒑閸涘﹤鍤柛瀣躬瀵鏁愰崱妯哄妳闂佹寧绋戠€氼噣寮冲☉銏♀拺闁硅偐鍋涙俊鑺ヤ繆閻愯埖顥夐柣锝囧厴瀹曨偊宕熼妸锔绘綌婵犳鍠楅敋鐎规洦鍓欓悾鐑藉Ψ閵夘喗瀵岄梺闈涚墕濡稒鏅堕敃鍌涚厱濠电姴鍠氬▓妯肩磼? {}", e.getMessage());
            }
        }
    }

    /**
     * 濠电姷鏁告慨鐑藉极閹间礁纾块柟瀵稿Х缁€濠囨煃瑜滈崜姘跺Φ閸曨垰鍗抽柛鈩冾殔椤忣亪鏌涘▎蹇曠闁哄矉缍侀獮鍥敆娴ｇ懓鍓电紓鍌欒閸嬫捇鏌涢埄鍐炬▍鐟滅増甯楅崵鍐煃閸濆嫬顎氬鑸靛姈閻撴洟鎮楅敐搴′簼閻忓繑澹嗛埀顒€鐏氬妯尖偓姘煎幘閹广垹鈹戠€ｎ亞锛滈梺缁樺姈閹矂宕?
     */
    public void addToSelection(BlockPos pos) { 
        if (pos != null) {
            emptySelectionBounds = null;
            selectionSet.add(pos);
            // 濠电姷顣藉Σ鍛村磻閹捐泛绶ゅù鐘差儏閻ゎ喗銇勯弽顐沪闁?v2.0: 婵犵數濮烽弫鎼佸磻閻樿绠垫い蹇撴缁€濠囨煃瑜滈崜姘辨崲濞戞瑥绶為悗锝庡亞椤︻厾绱撴担鎴掑惈闁稿鍋涢銉╁礋椤栨氨鐤€濡炪倖宸婚崑鎾绘煕閻愵亜濮傛慨濠冩そ瀹曟鎳栭埞鍨沪闂備礁鎼幊蹇曟崲閸愵煈鍤楅柛鏇ㄥ灠缁€瀣亜閺嶃劎鈽夐柍褜鍓欓悘姘辨崲濞戙垹绠ｉ柣鎴濇閻ヮ亜顪冮妶鍛闁绘妫欓、濠囨⒒娴ｄ警鏀伴柟娲讳簽缁骞嬮敃鈧崙?
            invalidateRendererCache();
        }
    }

    /**
     * 闂傚倸鍊搁崐椋庣矆娴ｈ櫣绀婂┑鐘插亞閻掔晫鎲歌箛鏇燁潟闁绘劕顕弧鈧梺鎼炲劀閸ヮ煉绱梻鍌欑閹诧紕鎹㈤崒娑樺灁閺夊牄鍔嶉崕鐔兼煥濠靛棙顥滈柣婵呭嵆濮婃椽宕烽鐘茬闁汇埄鍨弲娑⑩€﹂崶顒佺劶鐎广儱妫岄幏娲⒑閸涘﹦鈽夐柨鏇樺€楃划顓㈠磼閻愬鍘卞┑掳鍊撶粈渚€鍩㈤弴銏＄厱闁宠鍎虫禍鐐繆閻愵亜鈧牕顔忔繝姘；闁圭偓鐣禍婊堟煥閺冨浂鍤欓柣蹇ョ到闇?
     */
    public void addAllToSelection(Collection<BlockPos> positions) {
        emptySelectionBounds = null;
        selectionSet.addAll(positions);
        // 濠电姷顣藉Σ鍛村磻閹捐泛绶ゅù鐘差儏閻ゎ喗銇勯弽顐沪闁?v2.0: 婵犵數濮烽弫鎼佸磻閻樿绠垫い蹇撴缁€濠囨煃瑜滈崜姘辨崲濞戞瑥绶為悗锝庡亞椤︻厾绱撴担鎴掑惈闁稿鍋涢銉╁礋椤栨氨鐤€濡炪倖宸婚崑鎾绘煕閻愵亜濮傛慨濠冩そ瀹曟鎳栭埞鍨沪闂備礁鎼幊蹇曟崲閸愵煈鍤楅柛鏇ㄥ灠缁€瀣亜閺嶃劎鈽夐柍褜鍓欓悘姘辨崲濞戙垹绠ｉ柣鎴濇閻ヮ亜顪冮妶鍛闁绘妫欓、濠囨⒒娴ｄ警鏀伴柟娲讳簽缁骞嬮敃鈧崙?
        invalidateRendererCache();
    }

    /**
     * 婵犵數濮烽弫鎼佸磻濞戙埄鏁嬫い鎾跺枑閸欏繘鏌熺紒銏犳灍闁绘挴鍋撻梻浣瑰缁诲倿藝椤栫偞鍊块柛顭戝亖娴滄粓鏌熼崫鍕棞濞存粍鍎抽—鍐Χ韫囨挾妲ｉ梺鎼炲姀濞呮洜绮嬪澶婄濞撴艾娲﹂弲顒€鈹戦悩璇у伐闁硅櫕鍔欓幃锛勨偓锝庡亞缁♀偓闂佹眹鍨藉褎鐗庣紓浣哄亾濠㈡绮旇ぐ鎺戠畺?
     */
    public void removeFromSelection(BlockPos pos) { 
        if (pos != null) {
            emptySelectionBounds = null;
            selectionSet.remove(pos);
            // 濠电姷顣藉Σ鍛村磻閹捐泛绶ゅù鐘差儏閻ゎ喗銇勯弽顐沪闁?v2.0: 婵犵數濮烽弫鎼佸磻閻樿绠垫い蹇撴缁€濠囨煃瑜滈崜姘辨崲濞戞瑥绶為悗锝庡亞椤︻厾绱撴担鎴掑惈闁稿鍋涢銉╁礋椤栨氨鐤€濡炪倖宸婚崑鎾绘煕閻愵亜濮傛慨濠冩そ瀹曟鎳栭埞鍨沪闂備礁鎼幊蹇曟崲閸愵煈鍤楅柛鏇ㄥ灠缁€瀣亜閺嶃劎鈽夐柍褜鍓欓悘姘辨崲濞戙垹绠ｉ柣鎴濇閻ヮ亜顪冮妶鍛闁绘妫欓、濠囨⒒娴ｄ警鏀伴柟娲讳簽缁骞嬮敃鈧崙?
            invalidateRendererCache();
        }
    }
    
    /**
     * 濠电姷顣藉Σ鍛村磻閹捐泛绶ゅù鐘差儏閻ゎ喗銇勯弽顐沪闁?v2.0: 婵犵數濮烽弫鎼佸磻閻樿绠垫い蹇撴缁躲倝鏌涢幘妞诲亾闁稿鎸剧划顓炩槈濡娅ら梺鍝ュ枑濡炰粙寮诲☉銏犵労闁告劦浜栧Σ鍫ユ⒑閽樺鏆熼柛鐘崇墵瀵鎮㈤悡搴ｎ唹闂佸綊鍋婇崢鎹愩亹瑜斿铏圭磼濡偐绱伴梺绋匡攻椤ㄥ牆危閹版澘绠婚悹鍥皺閿涙粌鈹戦悙鏉戠仸闁荤喆鍎抽崰濠傤吋婢跺鎷洪柣搴ｆ闂勫嫬顭垮Ο璁崇箚闁伙絽澶囬崑鎾诲垂椤愶絿鍑￠柣搴㈠嚬閸樺ジ鈥﹂崶顏嗙杸婵炴垶顭傞埡鍛叆闁哄啫鍊瑰▍鏇犳喐閻楀牏鎳囨慨濠勭帛閹峰懘宕烽鐔诲即闂備礁鎲￠弻銊╂儔婵傜鐒垫い鎺嶇閸ゎ剟鏌涢妸銉ユ毐闁宠閰ｆ慨鈧柕鍫濇娴滄粓姊虹紒妯诲碍婵炲鍏樿棟妞ゆ洍鍋撴慨濠冩そ瀹曟﹢宕ｆ径瀣壍闂備胶顭堥敃銈囩礊婵犲洤绠栭柍銉︽灱閺嬪酣鏌熼柇锕€鏋ゆい?
     */
    public void setSelectionBoundsOverride(Box bounds) {
        emptySelectionBounds = normalizeBlockAlignedBox(bounds);
        invalidateRendererCache();
    }

    public void clearSelectionBoundsOverride() {
        emptySelectionBounds = null;
        invalidateRendererCache();
    }

    private void invalidateRendererCache() {
        try {
            SelectionRenderer.getInstance().invalidateCache();
        } catch (Exception e) {
            // 婵犵數濮烽弫鍛婃叏閻戝鈧倹绂掔€ｎ亞鍔﹀銈嗗坊閸嬫捇鏌涢悢閿嬪仴闁糕斁鍋撳銈嗗坊閸嬫挾绱撳鍜冭含妤?SelectionRenderer 婵犵數濮烽弫鎼佸磻閻愬搫鍨傞柛顐ｆ礀缁犱即鏌涘┑鍕姢闁活厽鎸鹃惀顏堝箚瑜滈崕宥吤瑰鍐Ш闁哄矉绱曟禒锔炬嫚閹绘帒顫氶梻浣侯焾椤戝啴宕濆澶娢﹂柛鏇ㄥ灱閺佸洭鏌ｉ弮鍫妞ゆ垵鍊荤槐鎾存媴閹绘帊澹曢梻浣告啞濞诧箓宕归柆宥嗗亗婵炴垯鍨洪悡鏇熴亜閹板墎鎮肩紒鐘愁焽閳ь剚绋掔换鍐崲濠靛棌鏋旈柛顭戝枟閻忔捇姊洪崫銉バｉ柣妤佹礋閹箖鎮滈挊澶岊唴闂佽姤锚閿涘鍩￠崘鈺佹瀾濠电姴锕ょ€氼剟顢氶柆宥嗙厱鐎光偓閳ь剟宕戦悙鐑樺亗闁靛濡囩粻楣冩煙鐎电鍓冲〒姘⊕娣囧﹪鎮▎蹇斿櫧缁炬儳銈稿鍫曞醇濞戞ê顬嬬紓浣哄У濮樸劎妲愰幒妤佸亹鐎规洖娲﹂崚娑㈡⒑鐠団€虫灈濠⒀嗗Г缁傛帡鏁冮崒娑樷偓閿嬨亜閹烘埈妲搁柟顔肩墦濮婂宕掑顑藉亾閻戣姤鍊块柨鏃堟暜閸嬫挾绮☉妯诲闁稿绻濋弻鏇熺箾閻愵剚鐝﹂梺?
            LOGGER.debug("[SelectionManager] 婵犵數濮烽弫鎼佸磻閻樿绠垫い蹇撴缁€濠囨煃瑜滈崜姘辨崲濞戞瑥绶為悗锝庡亞椤︻厾绱撴担鎴掑惈闁稿鍋涢銉╁礋椤栨氨鐤€濡炪倖宸婚崑鎾绘煕閻愵亜濮傛慨濠冩そ瀹曟鎳栭埞鍨沪闂備礁鎼幊蹇曟崲閸愵煈鍤楅柛鏇ㄥ灠缁€瀣亜閺嶃劎鈽夐柍褜鍓欓悘姘辨崲濞戙垹绠ｉ柣鎴濇閻ヮ亜顪冮妶鍛闁绘妫欓、濠囨⒒娴ｄ警鏀伴柟娲讳簽缁骞嬮敃鈧崙鐘层€掑锝呬壕闂佸搫鏈惄顖炪€侀弴銏℃櫜闁搞儮鏅濈粣妤€鈹戦悙鑼憼缂侇喖鐭傛俊鍫曞箹娴ｅ摜鐣洪悷婊呭鐢帞绮诲☉銏＄厓閺夌偞澹嗛ˇ锕€鈹戦鈧ˉ鎾舵閹惧瓨濯村ù鐘差儏閹界敻姊洪懡銈呮毐闁哄懏鐩幃楣冩倻閼恒儲娅滄繝銏ｅ煐钃遍柡鍜佸墮閳规垿鎮╃紒妯婚敪濠碘槅鍋呴〃濠囨偘椤旈敮鍋撻敐搴′簽缂佺娀绠栭弻鐔衡偓鐢殿焾娴狅箓鎮樿箛锝呭箻缂佽鲸甯楀鍕偓锝庡亞缁嬪洭姊洪幐搴㈢８闁搞劋绮欓妴渚€寮崼婵嗚€块棅顐㈡处閹搁攱绔熼弴鐐嶆棃鎮╅棃娑楃捕闂佽绻戠换鍫ュ箖濮椻偓椤㈡棃宕奸悢鍝勫箞闂備礁鍟块幖顐﹀磹婵犳艾违闁圭儤姊荤壕鍏笺亜閺冨浂娼愭繛鍛攻閵囧嫰濮€閿涘嫭鍒涙繝纰樷偓宕囧煟鐎规洖鐖奸崺鈩冪節閸? {}", e.getMessage());
        }
    }

    /**
     * 婵犵數濮烽弫鍛婃叏娴兼潙鍨傞柣鎾崇岸閺嬫牗绻涢幋鐐茬劰闁稿鎸搁～婵嬫偂鎼淬垻褰庢俊銈囧Х閸嬫盯宕婊勫床婵犻潧顑呴悙濠囨煏婵炲灝鍔楅柛瀣崌閹粓鎳為妷褍骞楅梻浣虹帛閺屻劑骞夐敍鍕偨闁告瑥顦伴崣蹇涙煥濠靛棙瀚呯€规悶鍎靛Λ浣瑰緞鐎ｎ剛鐦堟繝鐢靛Т閸婃悂寮搁妶澶嬬厱閹肩补鈧剚鍔夌紓?
     */
    public void handleClick(World world, BlockPos pos, boolean shift) {
        handleClick(world, pos, shift, null);
    }

    public void handleClick(World world, BlockPos pos, boolean shift, BlockHitResult hit) {
        LOGGER.info("[SelectionManager] Handle click pos={} shift={} currentTool={}",
            pos, shift, currentTool != null ? currentTool.getId() : "null");

        if (currentTool != null) {
            LOGGER.info("[SelectionManager] Dispatching tool click event");
            getEventProcessorInternal().processToolClick(world, pos, shift, false);

            LOGGER.info("[SelectionManager] Executing tool click logic");
            if (hit == null) currentTool.onClick(world, pos, shift);
            else currentTool.onClickHit(world, hit, shift);

            LOGGER.info("[SelectionManager] Notifying selection change");
            notifySelectionChanged();
        } else {
            LOGGER.warn("[SelectionManager] No active tool to handle click");
        }
    }

    public void handleDoubleClick(World world, BlockPos pos, boolean shift) {
        LOGGER.info("[SelectionManager] Handle double click pos={} shift={} currentTool={}",
                pos, shift, currentTool != null ? currentTool.getId() : "null");

        if (!(currentTool instanceof ClickSelectTool clickTool)) {
            // 非点选工具维持原行为
            handleClick(world, pos, shift);
            return;
        }

        LOGGER.info("[SelectionManager] Dispatching tool click event (double click)");
        getEventProcessorInternal().processToolClick(world, pos, shift, false);

        LOGGER.info("[SelectionManager] Executing tool double click logic");
        clickTool.onDoubleClick(world, pos, shift);

        LOGGER.info("[SelectionManager] Notifying selection change");
        notifySelectionChanged();
    }

    /**
     * 婵犵數濮烽弫鍛婃叏娴兼潙鍨傞柣鎾崇岸閺嬫牗绻涢幋鐐茬劰闁稿鎸搁～婵嬫偂鎼淬垻褰庢俊銈囧Х閸嬫盯宕婊勫床婵犻潧顑呴悙濠勬喐韫囨侗鏁婇柛鈩冪⊕閳锋垿鏌涘┑鍡楊伀鐞氼亪姊洪崨濠冪叆闁活厼鍊块妴渚€寮崼鐔锋異闂佸疇顫夐崕铏閻愵剛绠鹃柛顐ｇ箘娴犮垽鏌＄€ｎ偅宕岄柡灞剧〒閳ь剨缍嗛崑鍛焊椤撱垺鐓?
     * @param hitOrNull 闂傚倸鍊峰ù鍥敋瑜忛幑銏ゅ箛椤旇棄搴婇梺褰掑亰閸犳帡宕戦幘鎰佹僵闁绘挸瀛╅悵婵嬫倵鐟欏嫭绀€闁诲繑宀搁獮鍡涘籍閸惊鈺呮煏婢跺牆鍔ら柣娑掓櫊濮婄粯鎷呴悜妯烘畬闂佸鏉垮闁轰緡鍣ｉ幃銏ゆ偂鎼粹€充憾婵＄偑鍊栫敮鎺楀磹閼姐倕顥氶柦妯侯棦瑜版帗鏅查柛顐亝缂嶅牓鏌ｈ箛鎾剁闁告濞婂濠氭晲閸垻鏉搁梺鐟扮仢閸燁垶鍩㈤崼銉︹拺閺夌偞澹嗛ˇ锔剧磼婢跺骸鐓愮紒鍌涘浮閺佸啴宕掑☉妯峰亾闁垮浜滈柟鍝勬娴滃墽绱撴担鐟版暰缂佺姵鎸搁～蹇撁洪鍕獩婵犵數濮寸€氀勬叏閸ヮ剚鈷戦柟鑲╁仜婵＄晫绱掔拠鑼ⅵ妤犵偛锕ら埢搴ㄥ箻瀹曞浂鍚呴梻浣瑰濞插秹宕戦幘鍓佺＜闁绘瑥鎳愮粔顕€鏌＄仦绯曞亾閹颁礁鎮戦梺鍛婂姂閸斿矂鈥栨径鎰拻闁稿本鑹鹃鈺冪磼婢跺﹦绉虹€殿喖顭锋俊鍫曞幢濞嗘挻顎嶅┑鐘灱濞夋盯藝闁秵鍎庨幖娣妽閳锋帒霉閿濆懎寤洪柟鐑橆殔閻ら箖鏌ｅΟ鍝勬婵炴垯鍨圭粈鍐┿亜閺冨倵鎷℃繛鐓庯躬濮婃椽鎮欓挊澶婂闂佸憡鎸婚懝楣冣€﹂崶顒€绠荤紓浣姑禒顓炩攽閻樿宸ラ悗姘煎墴椤㈡挸顭ㄩ崘鐐瘜闁诲酣娼ф竟濠囨倿閻愵兙浜滄い蹇撳閺嗭絿鈧娲樼敮鎺楀煡婢跺娼╅柨婵嗘娴?null
     */
    public void handleDragStart(World world, BlockPos start, BlockHitResult hitOrNull) {
        if (currentTool != null) {
            // 闂傚倸鍊搁崐椋庣矆娓氣偓楠炲鏁撻悩鍐蹭画闂佹寧娲栭崐鎼佸垂閸岀偞鐓熼柕蹇嬪灪閺嗏晠鏌涘Δ浣圭殤闁逞屽墰閹虫挾鈧矮鍗冲畷鎴炵節閸パ呮焾闂佸憡绋戦悺銊╂偂韫囨搩鐔嗛悹楦挎婢ф洟鏌涢弮鈧銊╁焵椤掑倹鏆╁褎顨呰灋闁告劦鍠栭拑鐔兼煟閺傚灝鎮戦柣鎾卞劦閹鏁愭惔鈥愁潻濡炪値鍊ら崶銊у幗闁瑰吋鐣崹鍏肩珶濮椻偓閺岋綀绠涢弮鍌滅杽濡炪們鍨哄畝鎼佸极閹邦厼绶炲┑鐘插婵附淇婇悙顏勨偓鏍暜婵犲洦鍊块柨鏇炲€搁惌妤呯叓閸ャ劎鈯曢柛濠勬暬閺屻劌鈹戦崱妞诲亾閻熸壋鏋嶉柛銉墯閻撶喖鏌曟繝蹇曠暠闁诲繈鍎靛Λ?
            getEventProcessorInternal().processToolDragStart(world, start);
            
            // 闂傚倸鍊搁崐椋庣矆娴ｉ潻鑰块梺顒€绉甸崑锟犳煙閹増顥夋鐐灲閺屽秹宕崟顐熷亾瑜版帒绾ч柟闂寸劍閻撶喖骞栧ǎ顒€鈧倕顭囬幇鐗堢厵妞ゆ棁鍋愰崺锝団偓瑙勬礃濞茬喖寮婚崱妤婂悑闁告侗鍨抽崢顒勬⒒娴ｄ警娼掗柛鏇炵仛閻ｅ墎绱撴担鍝勵€岄柛銊ョ埣瀵鍨鹃幇浣告倯闂佸憡鍔戦崝宀勨€栭崼婵愭富闁靛牆鎳愮粻娲煕鐎ｎ偄濮嶉柛鈹惧亾濡炪倖甯婄欢锟犲疮韫囨稒鐓曢柣妯哄暱濞搭喚鈧娲橀崹鍧楃嵁濮椻偓瀵剟濡烽敂鑺ユ緫濠碉紕鍋戦崐鏍ь潖婵犳艾鐓曢柛顐犲劚绾惧潡鏌￠崘銊у闁绘挸鍟伴幉绋款煥閸繄顦┑顔斤供閸庣敻鏁愭径濠勵唺闂佸搫鍟犻崑鎾淬亜閹邦垰袚闁靛洤瀚伴獮鍥醇閺囩噥鈧秹姊?-闂傚倸鍊搁崐椋庣矆娓氣偓楠炲鏁撻悩鍐蹭画闂侀潧顦弲娑氬閸︻厽鍠愰柣妤€鐗嗙粭鎺撴叏鐟欏嫮鍙€闁哄矉缍佸顒勫垂椤旇棄鈧垶姊洪崫鍕闁告挾鍠栭獮鍐潨閳ь剟骞冨▎鎴炲磯閺夌偟澧楅惈蹇涙⒑閸濆嫷妲撮柡鍛矒瀵濡搁埡浣哄幋闂佺鎻粻鎴犲閸忚偐绠鹃柟杈剧秮閸濇椽鏌ｉ敐鍛仮婵﹨娅ｇ划娆撴嚄椤栵絾钑夐梻浣告啞閺屻劌霉閻戣棄绀嗛柟鐑橆殔閸ㄥ倹銇勯幇鈺佺伄缂佹劗鍋炵换婵嬫偨闂堟刀銏ゆ煕婵犲偆鐓兼鐐插暞缁轰粙宕ㄦ繝鍕箺闂備胶绮崝鏇㈩敋椤撱垹鐓熼柕鍫濐槹閻撴洟鏌￠崘锝呬壕闂佹悶鍔庨弫濠氬灳閿曞倸鐐婇柕濞垮労閸ゃ倝鏌ｆ惔銏⑩姇闁挎岸鏌嶈閸撴盯宕楀鈧濠氭晲閸偅些闂備胶顢婃慨銈囧垝鎼达絽鍨?
            currentTool.onDragStart(world, start, hitOrNull);

            // 闂傚倷娴囬褏鈧稈鏅犻、娆撳冀椤撶偟鐛ラ梺鍦劋椤ㄥ懐澹曟繝姘厵闁绘劦鍓氶悘閬嶆煛閳ь剟鎳為妷锝勭盎闂佸搫鍟崐鐢稿箯閿熺姵鐓曢幖杈剧磿缁犱即妫佹径鎰厱闊洦娲栫敮璺衡攽椤旇偐肖闁逞屽墲椤煤濮椻偓閵嗗啯绻濋崶褏鐣哄┑鐘诧工閹虫劖銇欓幎鑺ュ€甸柨婵嗛娴滄繃銇勯幘铏仴婵﹥妞介幊锟犲Χ閸涱喚鈧箖姊洪懡銈呮瀭闁稿海鏁婚獮鍐樄闁诡喗鐟╁畷褰掝敃椤愶絿绋愬┑鐘垫暩閸嬫稑螞濡も偓闇夋慨姗嗗劒瑜版帒鍐€妞ゆ挾鍠撻崢閬嶆⒑閺傘儲娅呴柛鐔跺嵆閸┿垽骞樼紒妯煎幈闁诲函缍嗛崑鍛焊閹殿喒鍋撻崹顐ｇ凡閻庢凹鍘鹃幑銏犫攽閸ャ劌顎撻梺鎯х箰濠€閬嶅储椤掑嫭鈷掗柛灞剧懆閸忓本銇勯鐐靛ⅱ闁瑰箍鍨介獮鎺懳旈埀顒勬嫅閻斿鐔嗛柤鎼佹涧婵洭鏌涘鎰佹綈缂佺粯绻冪换婵嬪磼濮橆厾浜鹃梻浣告憸閸犲酣骞婂Ο渚殨闁割偅娲栭柋鍥ㄣ亜閹板灚绶氱紒銊ㄦ椤啴濡惰箛鏇犵獥闂佸憡顨嗘繛濠囩嵁?setPreviewBox 闂傚倸鍊峰ù鍥敋瑜庨〃銉х矙閸柭も偓鍧楁⒑椤掆偓缁夊澹曟繝姘厽闁归偊鍓氶埢鏇熺箾閹炬剚鐓奸柡灞剧〒娴狅箓骞嗚閺嬫瑧绱撴担鐟版暰缂傚秳绶氬璇测槈閵忕姴宓嗛梺闈涱焾閸庢煡鎮甸灏栨斀闁绘劖褰冮幃鎴炰繆椤愩垹鏆ｇ€殿喖顭锋俊鎼佸Ψ閵忊槅娼旀繝纰樻閸ㄧ敻宕戦幇鏉跨妞ゆ牗绋撶粻楣冩煛婢跺鐏╂慨锝囧仱閺岋繝宕ㄩ姣裤垽鏌ｉ敐鍛Щ閾绘牠鏌嶈閸撶喖銆佸Ο鑽ら檮缂佸鐏濈粣娑橆渻閵堝棙灏ㄩ柛鎾寸箞楠炲瀵肩€涙ǚ鎷婚梺绋挎湰閻熝囧礉瀹ュ洦鍠愰柡澶婄仢閺嗙喓绱掗鑺ヮ梿闁靛洦鍔欓獮鎺斺偓锛卞啩澹曢梺绋跨灱閸嬫盯鎮″☉銏＄厱闁硅埇鍔嶅▍鍛存煛鐎ｎ亜鈧灝顫忓ú顏勭闁圭粯甯婄花鑲╃磽娓氬洤鏋涢梺甯秮楠?O(n^3) 婵犵數濮烽。钘壩ｉ崨鏉戠；闁告侗鍙庨悢鍡樹繆椤栨氨姣為柛瀣尭椤繈鎮℃惔锝勬闂備焦瀵х换鍕磻濞戙埄鏁囧┑鍌滎焾閻愬﹪鏌曟繛鍨姶闁逞屽墯閻╊垰顫忓ú顏勭閹艰揪绲哄Σ鍫ユ煟鎼淬垹鍤柛锝忕到椤曪綁骞庣粵瀣櫌闂佸憡娲﹂崜娑㈠矗?
            String toolId = currentTool.getId();
            if (!"box".equalsIgnoreCase(toolId) && !"box_v3".equalsIgnoreCase(toolId)) {
                com.director.client.renderer.ToolPreviewManager.getInstance().startDragPreview(start);
            }
        }
    }

    /**
     * 婵犵數濮烽弫鍛婃叏娴兼潙鍨傞柣鎾崇岸閺嬫牗绻涢幋鐐茬劰闁稿鎸搁～婵嬫偂鎼淬垻褰庢俊銈囧Х閸嬫盯宕婊勫床婵犻潧顑呴悙濠勬喐韫囨侗鏁婇柛鈩冪⊕閳锋垿鏌涘┑鍡楊伀鐞氼亪姊洪崨濠冪叆闁活厼鍊块妴渚€寮埀顒傜紦娴犲宸濆┑鐘插楠炴劙姊绘担瑙勫仩闁稿孩绮撳畷銊╊敊閽樺鐏堥梻?
     * @param hitOrNull 闂傚倸鍊峰ù鍥敋瑜忛幑銏ゅ箛椤旇棄搴婇梺褰掑亰閸犳帡宕戦幘鎰佹僵闁绘挸瀛╅悵婵嬫倵鐟欏嫭绀€闁诲繑宀搁獮鍡涘籍閸惊鈺呮煏婢跺牆鍔ら柣娑掓櫊濮婄粯鎷呴悜妯烘畬闂佸鏉垮闁轰緡鍣ｉ幃銏ゆ偂鎼粹€充憾婵＄偑鍊栫敮鎺楀磹閼姐倕顥氶柦妯侯棦瑜版帗鏅查柛顐亝缂嶅牓鏌ｈ箛鎾剁闁告濞婂濠氭晲閸垻鏉搁梺鐟扮仢閸燁垶鍩㈤崼銉︹拺閺夌偞澹嗛ˇ锔剧磼婢跺骸鐓愮紒鍌涘浮閺佸啴宕掑☉妯峰亾闁垮浜滈柟鍝勬娴滃墽绱撴担鐟版暰缂佺姵鎸搁～蹇撁洪鍕獩婵犵數濮寸€氀勬叏閸ヮ剚鈷戦柟鑲╁仜婵＄晫绱掔拠鑼ⅵ妤犵偛锕ら埢搴ㄥ箻瀹曞浂鍚呴梻浣瑰濞插秹宕戦幘鍓佺＜闁绘瑥鎳愮粔顕€鏌＄仦绯曞亾閹颁礁鎮戦梺鍛婂姂閸斿矂鈥栨径鎰拻闁稿本鑹鹃鈺冪磼婢跺﹦绉虹€殿喖顭锋俊鍫曞幢濞嗘挻顎嶅┑鐘灱濞夋盯藝闁秵鍎庨幖娣妽閳锋帒霉閿濆懎寤洪柟鐑橆殔閻ら箖鏌ｅΟ鍝勬婵炴垯鍨圭粈鍐┿亜閺冨倵鎷℃繛鐓庯躬濮婃椽鎮欓挊澶婂闂佸憡鎸婚懝楣冣€﹂崶顒€绠荤紓浣姑禒顓炩攽閻樿宸ラ悗姘煎墴椤㈡挸顭ㄩ崘鐐瘜闁诲酣娼ф竟濠囨倿閻愵兙浜滄い蹇撳閺嗭絿鈧娲樼敮鎺楀煡婢跺娼╅柨婵嗘娴?null
     */
    public void handleDragUpdate(World world, BlockPos current, BlockHitResult hitOrNull) {
        if (currentTool != null) {
            // 闂傚倸鍊搁崐椋庣矆娓氣偓楠炲鏁撻悩鍐蹭画闂佹寧娲栭崐鎼佸垂閸岀偞鐓熼柕蹇嬪灪閺嗏晠鏌涘Δ浣圭殤闁逞屽墰閹虫挾鈧矮鍗冲畷鎴炵節閸パ呮焾闂佸憡绋戦悺銊╂偂韫囨搩鐔嗛悹楦挎婢ф洟鏌涢弮鈧銊╁焵椤掑倹鏆╁褎顨呰灋闁告劦鍠栭拑鐔兼煟閺傚灝鎮戦柣鎾卞劦閹鏁愭惔鈥愁潻濡炪値鍊ら崶銊у幗闁瑰吋鐣崹鍏肩珶濡崵绠鹃悘蹇旂墤閸嬫捇骞囨担鍛婎吙闂佽娴烽弫鍝ユ兜閸洖纾婚柟鐐灱濡插牊绻涢崨鐗堢彧闁搞劌娼￠獮鍐晸閻樿尙鍔﹀銈嗗笂閼冲墎绮绘ィ鍐╁€垫繛鎴炵懐閻掍粙鏌ｉ鐑囨敾闁靛洤瀚伴獮瀣攽閸♀晙鎮ｉ梻?
            getEventProcessorInternal().processToolDragUpdate(world, current, current);
            
            // 闂傚倸鍊搁崐椋庣矆娴ｉ潻鑰块梺顒€绉甸崑锟犳煙閹増顥夋鐐灲閺屽秹宕崟顐熷亾瑜版帒绾ч柟闂寸劍閻撶喖骞栧ǎ顒€鈧倕顭囬幇鐗堢厵妞ゆ棁鍋愰崺锝団偓瑙勬礃濞茬喖寮婚崱妤婂悑闁告侗鍨抽崢顒勬⒒娴ｄ警娼掗柛鏇炵仛閻ｅ墎绱撴担鍝勵€岄柛銊ョ埣瀵鍨鹃幇浣告倯闂佸憡鍔戦崝宀勨€栭崼婵愭富闁靛牆鎳愮粻浼存煏閸喐鍊愮€殿喖顭烽弫鎾绘偐閼碱剙鈧偤鎮峰鍐妤犵偞顨婇幃鈺冪磼濡厧骞愰梺璇茬箳閸嬬偤寮告繝姘卞彆妞ゆ帒瀚悡娑㈡倶閻愯泛袚闁搞倕娲ㄩ埀顒侇問閸犳鍒婇悾宀€涓嶆繛鎴欏灩閸楁娊鏌ｉ幇顓у晱濞村吋鐗犲?-闂傚倸鍊搁崐椋庣矆娓氣偓楠炲鏁撻悩鍐蹭画闂侀潧顦弲娑氬閸︻厽鍠愰柣妤€鐗嗙粭鎺撴叏鐟欏嫮鍙€闁哄矉缍佸顒勫垂椤旇棄鈧垶姊洪崫鍕闁告挾鍠栭獮鍐潨閳ь剟骞冨▎鎴炲磯閺夌偟澧楅惈蹇涙⒑閸濆嫷妲撮柡鍛矒瀵濡搁埡浣哄幋闂佺鎻粻鎴犲閸忚偐绠鹃柟杈剧秮閸濇椽鏌ｉ敐鍛仮婵﹨娅ｇ划娆撴嚄椤栵絾钑夐梻浣告啞閺屻劌霉閻戣棄绀嗛柟鐑橆殔閸ㄥ倹銇勯幇鈺佺伄缂佹劗鍋炵换婵嬫偨闂堟刀銏ゆ煕婵犲偆鐓兼鐐插暞缁轰粙宕ㄦ繝鍕箺闂備胶绮崝鏇㈩敋椤撱垹鐓熼柕鍫濐槹閻撴洟鏌￠崘锝呬壕闂佹悶鍔庨弫濠氬灳閿曞倸鐐婇柕濞垮労閸ゃ倝鏌ｆ惔銏⑩姇闁挎岸鏌嶈閸撴盯宕楀鈧濠氭晲閸偅些闂備胶顢婃慨銈囧垝鎼达絽鍨?
            currentTool.onDragUpdate(world, current, hitOrNull);

            // 闂傚倸鍊搁崐椋庣矆娓氣偓楠炴牠顢曢埛姘そ婵¤埖寰勭€ｎ亙妲愰梻渚€娼ц墝闁哄懏鐩幏鎴︽偄鐏忎焦鏂€闂佺粯蓱瑜板啯绂嶉悙鐑樼厱闁绘棃鏀遍崵鍥煛鐏炵偓绀冪€垫澘瀚板畷鐓庘攽閸℃娼涢梺璇叉捣閺佸憡鏅跺Δ鍛摕闁靛鍔庢禍閬嶆⒒娴ｅ憡鎯堟い锔诲灦閹ê鈹戠€ｅ灚鏅滃銈嗗笂闂勫秵绂嶅鍕╀簻闁规壋鏅涢悘顕€寮崼銉︹拺閺夌偞澹嗛ˇ锔剧磼婢跺本鍤€闁伙綁鏀辩缓浠嬪川婵犲倷绨藉┑鐐舵彧缂嶁偓妞ゎ偄顦靛鎶芥偐缂佹ǚ鎷婚梺绋挎湰閻熝呮嫻娴煎瓨鐓曢悗锝庝簻椤忣參鎸婂┑鍥ヤ簻闁哄秲鍔庨埥澶嬨亜閺囶澀鎲鹃柡宀€鍠栭幃褔宕奸悢鍝勫殥缂傚倷璁查崑鎾绘煕瀹€鈧崑鐐烘偂閻斿吋鐓忛柛顐ｇ箞椤庢鏌ｈ箛鏇炐ｇ紒缁樼洴瀹曞ジ鎮㈡總澶嬵棆闂備線鈧偛鑻晶鍙夈亜椤愩埄妯€闁诡喗妞藉鎾偐閹绘帞浜伴梻浣告啞閹稿棝宕ㄩ婊冨Ц闂備浇顕ч崙鐣岀礊閸℃稑绀堟慨妯诲閸?setPreviewBox 闂傚倸鍊峰ù鍥敋瑜庨〃銉х矙閸柭も偓鍧楁⒑椤掆偓缁夊澹曟繝姘厽闁归偊鍓氶埢鏇熺箾閹炬剚鐓奸柡灞剧〒娴狅箓骞嗚閺嬫瑧绱撴担鐟版暰缂傚秳绶氬璇测槈閵忕姴宓嗛梺闈涱焾閸庢煡鎮甸灏栨斀闁绘劖褰冮幃鎴炰繆椤愩垹鏆ｇ€?
            String toolId = currentTool.getId();
            if (!"box".equalsIgnoreCase(toolId) && !"box_v3".equalsIgnoreCase(toolId)) {
                com.director.client.renderer.ToolPreviewManager.getInstance().updateDragPreview(current);
            }
        }
    }

    /**
     * 婵犵數濮烽弫鍛婃叏娴兼潙鍨傞柣鎾崇岸閺嬫牗绻涢幋鐐茬劰闁稿鎸搁～婵嬫偂鎼淬垻褰庢俊銈囧Х閸嬫盯宕婊勫床婵犻潧顑呴悙濠勬喐韫囨侗鏁婇柛鈩冪⊕閳锋垿鏌涘┑鍡楊伀鐞氼亪姊洪崨濠冪叆闁活厼鍊块妴渚€寮崼鐔锋異闂佸啿鎼崯浼存晬濠靛洨绠鹃弶鍫濆⒔缁夘剚銇勯銏╂Ш濞存粍鎮傞幃褔宕奸姀銏╁晭?
     * @param hitOrNull 闂傚倸鍊峰ù鍥敋瑜忛幑銏ゅ箛椤旇棄搴婇梺褰掑亰閸犳帡宕戦幘鎰佹僵闁绘挸瀛╅悵婵嬫倵鐟欏嫭绀€闁诲繑宀搁獮鍡涘籍閸惊鈺呮煏婢跺牆鍔ら柣娑掓櫊濮婄粯鎷呴悜妯烘畬闂佸鏉垮闁轰緡鍣ｉ幃銏ゆ偂鎼粹€充憾婵＄偑鍊栫敮鎺楀磹閼姐倕顥氶柦妯侯棦瑜版帗鏅查柛顐亝缂嶅牓鏌ｈ箛鎾剁闁告濞婂濠氭晲閸垻鏉搁梺鐟扮仢閸燁垶鍩㈤崼銉︹拺閺夌偞澹嗛ˇ锔剧磼婢跺骸鐓愮紒鍌涘浮閺佸啴宕掑☉妯峰亾闁垮浜滈柟鍝勬娴滃墽绱撴担鐟版暰缂佺姵鎸搁～蹇撁洪鍕獩婵犵數濮寸€氀勬叏閸ヮ剚鈷戦柟鑲╁仜婵＄晫绱掔拠鑼ⅵ妤犵偛锕ら埢搴ㄥ箻瀹曞浂鍚呴梻浣瑰濞插秹宕戦幘鍓佺＜闁绘瑥鎳愮粔顕€鏌＄仦绯曞亾閹颁礁鎮戦梺鍛婂姂閸斿矂鈥栨径鎰拻闁稿本鑹鹃鈺冪磼婢跺﹦绉虹€殿喖顭锋俊鍫曞幢濞嗘挻顎嶅┑鐘灱濞夋盯藝闁秵鍎庨幖娣妽閳锋帒霉閿濆懎寤洪柟鐑橆殔閻ら箖鏌ｅΟ鍝勬婵炴垯鍨圭粈鍐┿亜閺冨倵鎷℃繛鐓庯躬濮婃椽鎮欓挊澶婂闂佸憡鎸婚懝楣冣€﹂崶顒€绠荤紓浣姑禒顓炩攽閻樿宸ラ悗姘煎墴椤㈡挸顭ㄩ崘鐐瘜闁诲酣娼ф竟濠囨倿閻愵兙浜滄い蹇撳閺嗭絿鈧娲樼敮鎺楀煡婢跺娼╅柨婵嗘娴?null
     */
    public void handleDragEnd(World world, BlockPos end, BlockHitResult hitOrNull) {
        if (currentTool != null) {
            // 闂傚倸鍊搁崐椋庣矆娓氣偓楠炲鏁撻悩鍐蹭画闂佹寧娲栭崐鎼佸垂閸岀偞鐓熼柕蹇嬪灪閺嗏晠鏌涘Δ浣圭殤闁逞屽墰閹虫挾鈧矮鍗冲畷鎴炵節閸パ呮焾闂佸憡绋戦悺銊╂偂韫囨搩鐔嗛悹楦挎婢ф洟鏌涢弮鈧銊╁焵椤掑倹鏆╁褎顨呰灋闁告劦鍠栭拑鐔兼煟閺傚灝鎮戦柣鎾卞劦閹鏁愭惔鈥愁潻濡炪値鍊ら崶銊у幗闁瑰吋鎯屽鈧ù婧垮灪缁绘稒寰勭€ｎ偆顦┑鈥冲级閸旀瑩鐛幒鎳虫棃鍩€椤掑倻涓嶅┑鐘崇閸婂灚绻涢幋鐑嗕痪妞ゅ繐鐗婇崕宥夋煏韫囥儳纾跨紒鐘荤畺閹鈽夊▎妯煎姺闂佹椿鍘奸敃銉╁Φ閸曨垰绠ｆ繝闈涙－娴犲ジ姊?
            getEventProcessorInternal().processToolDragEnd(world, end, end);
            
            // 闂傚倸鍊搁崐椋庣矆娴ｉ潻鑰块梺顒€绉甸崑锟犳煙閹増顥夋鐐灲閺屽秹宕崟顐熷亾瑜版帒绾ч柟闂寸劍閻撶喖骞栧ǎ顒€鈧倕顭囬幇鐗堢厵妞ゆ棁鍋愰崺锝団偓瑙勬礃濞茬喖寮婚崱妤婂悑闁告侗鍨抽崢顒勬⒒娴ｄ警娼掗柛鏇炵仛閻ｅ墎绱撴担鍝勵€岄柛銊ョ埣瀵鍨鹃幇浣告倯闂佸憡鍔戦崝宀勨€栭崼婵愭富闁靛牆鎳愮粻娲煕鐎ｎ偄濮夋俊鍙夊姍楠炴鈧稒锚椤庢捇鏌ｉ悢鍝ユ噧閻庢凹鍓熷Λ鍕吋閸涱亝鏂€闂佺粯鍔楅。浠嬪箯閿熺姵鐓曢悗锝庝悍闊剛鈧鍠栭…宄扮暦閵娾晛绾ч柟瀛樼箓閹搞倝姊绘繝搴′簻婵炶绠戠叅闁哄稁鍋嗛崡姘攽閸屾碍鍟為柍?-闂傚倸鍊搁崐椋庣矆娓氣偓楠炲鏁撻悩鍐蹭画闂侀潧顦弲娑氬閸︻厽鍠愰柣妤€鐗嗙粭鎺撴叏鐟欏嫮鍙€闁哄矉缍佸顒勫垂椤旇棄鈧垶姊洪崫鍕闁告挾鍠栭獮鍐潨閳ь剟骞冨▎鎴炲磯閺夌偟澧楅惈蹇涙⒑閸濆嫷妲撮柡鍛矒瀵濡搁埡浣哄幋闂佺鎻粻鎴犲閸忚偐绠鹃柟杈剧秮閸濇椽鏌ｉ敐鍛仮婵﹨娅ｇ划娆撴嚄椤栵絾钑夐梻浣告啞閺屻劌霉閻戣棄绀嗛柟鐑橆殔閸ㄥ倹銇勯幇鈺佺伄缂佹劗鍋炵换婵嬫偨闂堟刀銏ゆ煕婵犲偆鐓兼鐐插暞缁轰粙宕ㄦ繝鍕箺闂備胶绮崝鏇㈩敋椤撱垹鐓熼柕鍫濐槹閻撴洟鏌￠崘锝呬壕闂佹悶鍔庨弫濠氬灳閿曞倸鐐婇柕濞垮労閸ゃ倝鏌ｆ惔銏⑩姇闁挎岸鏌嶈閸撴盯宕楀鈧濠氭晲閸偅些闂備胶顢婃慨銈囧垝鎼达絽鍨?
            currentTool.onDragEnd(world, end, hitOrNull);

            // 缂傚倸鍊搁崐鎼佸磹閹间礁纾归柣鎴ｅГ閸婂潡鏌ㄩ弴鐐测偓鍝ョ不娴煎瓨鍋ｉ柛銉戝嫧鏋欓梺缁樺笩婵倝濡甸崟顖氱疀闁宠桨鑳堕崝鎾⒑閸濄儱鏋庨柟铏耿瀵寮撮悢椋庣獮闂佸壊鍋呯换鍌涙叏鎼淬劍鍊甸柣銏ゆ涧椤ｅジ鏌＄仦璇插闁诲繐顑夊娲传閸曞灚笑闂佽绻戠换鍫ャ€侀弮鍫晢濞达絽鍚€缁ㄨ顪冮妶鍡楀闁搞劎绮弲銉╂⒒娴ｈ姤銆冪紒鈧担铏圭煋闁荤喐澹嗛弳锕€鈹戦崒姘暈闁稿妫楅湁闁挎繂鐗滃鎰版煛閸℃瑥鈻堟慨濠傤煼瀹曟帒鈻庨幋锝囩崶闂備胶顭堥鍛偓姘濡喎顪冮妶鍡欏缂佸鍨块、姘舵焼瀹ュ棛鍘甸梺缁橆殔閻楀﹦娆㈤懠顒傜＜闁逞屽墴瀹曟帡鎮欑€电骞楅梻渚€娼ч悧鍡橆殽閹间焦鍊堕柣妯虹－缁犻箖鏌涢銈呮瀻妞ゃ儱顑夐弻宥堫檨闁告挻绻堥敐鐐村緞閹邦厼浠遍梺鍝勬川婵挳宕瑰┑瀣厱闁圭偓顨呴幊鎰版倿婵傚憡鐓熼幖鎼灣缁夌敻鏌涢幘瀛樼殤闁?clearPreview闂?
            String toolId = currentTool.getId();
            if (!"box".equalsIgnoreCase(toolId) && !"box_v3".equalsIgnoreCase(toolId)) {
                com.director.client.renderer.ToolPreviewManager.getInstance().endDragPreview();
            }
            
            // 濠电姷顣藉Σ鍛村磻閹捐泛绶ゅù鐘差儏閻ゎ喗銇勯弽顐沪闁?v2.0: 婵犵數濮烽弫鎼佸磻閻樿绠垫い蹇撴缁€濠囨煃瑜滈崜姘辨崲濞戞瑥绶為悗锝庡亞椤︻厾绱撴担鎴掑惈闁稿鍋涢銉╁礋椤栨氨鐤€濡炪倖宸婚崑鎾绘煕閻愵亜濮傛慨濠冩そ瀹曟鎳栭埞鍨沪闂備礁鎼幊蹇曟崲閸愵煈鍤楅柛鏇ㄥ灠缁€瀣亜閺嶃劎鈽夐柍褜鍓欓悘姘辨崲濞戙垹绠ｉ柣鎴濇閻ヮ亜顪冮妶鍛闁绘妫欓、濠囨⒒娴ｄ警鏀伴柟娲讳簽缁骞嬮敃鈧崙鐘层€掑锝呬壕闂佸搫鏈惄顖炪€侀弴銏╂晝闁靛繒濯鍓х磽閸屾瑨顔夐柛瀣崌閺屾盯寮撮妸銉т画闂佺粯鎸婚悷鈺侇潖濞差亜鍨傛い鏇炴噹閸撹櫕绻濋埛鈧仦钘夆拫闂佽鍠楅〃鍛达綖濠靛鎯炴い鎰╁€戦埀顒€锕︾槐鎾存媴娴犲鎽甸柣銏╁灲缁绘繈鎮伴鍢夌喓浜搁弽褌澹曞┑鐐村灦椤忣亪顢旈崼鐔峰壄闂侀潧绻堥崐鏍煕閹烘垯鈧帒顫濋浣规倷婵炲瓨绮嶇换鍫ュ蓟閵堝牄浜归柟鐑樻⒒閺嗩偊姊虹拠鈥虫灁闁稿酣娼ч悾閿嬬附缁嬪灝宓嗛梺缁樺姉閺佹悂寮堕幖浣光拻濠电姴楠告禍婊勭箾鐠囇呯暤妤犵偞鍔栫换婵嗩潩椤掆偓閹偤姊洪崨濠冨闁搞劑浜堕幃锟犳偄閹肩偘绨婚梺褰掑亰閸犳牠寮告惔鈭剁懓顭ㄩ崼銏㈡毇濠殿喖锕︾划顖滅箔閻旂厧鐐婄憸宀€鑺辩拠宸富闁靛牆绻愰惁婊堟煕閵娿劍鐝紒鍌氱Ч楠炴牗绗熼崶銊︽珫闂備胶绮崝妯间焊濞嗘挸浼犳俊銈呮噺閳锋垿鏌ゆ慨鎰偓鏇㈠几閹寸偟绡€闁靛繆妲呴悞鐣岀磼鏉堚晛浠︾紒妤冨枛閸┾偓妞ゆ帒瀚拑?
            invalidateRendererCache();
            
            // 闂傚倸鍊搁崐鎼佸磹妞嬪孩顐介柨鐔哄Т绾惧鏌涘☉鍗炲季婵炲皷鏅犻弻鏇熺箾閻愵剚鐝曢梺绋款儏閸婂潡寮婚妸鈺傚亜闁告繂瀚呴敐澶嬬厽闁圭儤娲﹂崵娆愩亜椤撯剝纭堕柟鐟板缁楃喖顢涘顒€顥嶅┑锛勫亼閸婃洜鎹㈤崼銉ョ？闁汇垻顭堥拑鐔哥箾閹寸們姘跺几鎼淬劍鐓欐い鏍ㄥ嚬濞堢姴霉濠婂懎浠遍柛鈹惧亾?
            notifySelectionChanged();
        }
    }

    /**
     * 濠电姷鏁告慨鐢割敊閺嶎厼闂い鏍ㄧ矊缁躲倝鏌ｉ敐鍛拱鐎规洘鐓￠弻鐔兼偋閸喓鍑＄紓浣哄閸犳骞堥妸銉庣喖骞愭惔锝冣偓鎰版⒑閸涘娈曞┑鐐诧躬楠炲啫螖閳ь剟鍩ユ径濞炬瀺闁惧浚鍋勯悘鎾煙椤曞棛绡€闁糕斁鍋?
     */
    public void tick(World world) {
        if (currentTool != null) {
            currentTool.tick(world);
        }
    }

    /**
     * 濠电姷鏁告慨鐑藉极閹间礁纾块柟瀵稿Х缁€濠囨煃瑜滈崜姘跺Φ閸曨垰鍗抽柛鈩冾殔椤忣亪鏌涘▎蹇曠闁哄矉缍侀獮鍥敊閻撳骸顬嗛梻浣虹帛鐢喖顢氳閳ワ妇鎹勯妸锕€纾繛鎾村嚬閸ㄤ即宕滈弶娆炬富闁靛牆鎳愮粻鐐烘煕鎼达絾鏆€殿喛顕ч埥澶娢熼柨瀣偓濠氭⒑鐠団€崇仩妞ゃ劌瀛╃粋宥夋倷閸濆嫮鍔﹀銈嗗坊閸嬫捇鏌ｈ箛鏂垮摵闁诡噯绻濋弫鎾绘偐閼碱剛鏆伴梻浣告啞濞诧箓宕归幍顔句笉闁挎繂妫涚弧鈧梻鍌氱墛缁嬫帡骞栭幇鐗堢厱闁规儳纾崺锝嗘叏?
     */
    public void addSelectionChangeListener(Consumer<SelectionState> listener) {
        selectionChangeListeners.add(listener);
    }


    /**
     * 闂傚倸鍊搁崐鎼佸磹妞嬪孩顐介柨鐔哄Т绾惧鏌涘☉鍗炲季婵炲皷鏅犻弻鏇熺箾閻愵剚鐝曢梺绋款儏閸婂潡寮婚妸鈺傚亜闁告繂瀚呴敐澶嬬厽闁圭儤娲﹂崵娆愩亜椤撯剝纭堕柟鐟板缁楃喖顢涘顒€顥嶅┑锛勫亼閸婃洜鎹㈤崼銉ョ？闁汇垻顭堥拑鐔兼煥濠靛棙鍟掗柣鏃傚帶閸ㄥ倹銇勯弮鈧崕宕囨暜閸ф鈷掑〒姘ｅ亾闁逞屽墰閸嬫盯鎳熼鐐插偍闁告縿鍎崇壕濂告煃瑜滈崜姘跺箯閸涱喗鍙忛柟閭︿簼閻繐鈹戦悩顔肩伇闁糕晜鐗犲畷婵嬪即閻樼數鐒?
     */
    private void notifySelectionChanged() {
        if (currentTool != null) {
            SelectionState state = currentTool.getCurrentSelection();
            
            // 闂傚倸鍊搁崐椋庣矆娓氣偓楠炲鏁嶉崟顒佹濠德板€曢崯浼存儗濞嗘挻鐓欓悗鐢殿焾鍟哥紒鎯у綖缁瑩寮婚悢鐓庣鐟滃繒鏁☉銏＄厽闁圭儤娲﹂崵娆愩亜椤撯剝纭堕柟鐟板缁楃喖顢涘顒€顥嶅┑锛勫亼閸婃洜鎹㈤崼銉ョ？闁汇垻顭堥拑鐔哥箾閹寸們姘跺几鎼淬劍鐓欐い鏍ㄥ嚬濞堢姴霉濠婂懎浠遍柛鈹惧亾濡炪倖甯掔€氼厼鈽夎閳ь剚顔栭崰鏍ㄦ櫠鎼达絽鍨濋悗锝庝憾閸氬鏌涢妷顖滃埌濞存粓绠栭弻銊モ攽閸℃せ鍋撻悷鎵虫瀺闁糕剝菧娴?
            SelectionChangedEvent event = getSelectionChangedEvent(state);

            // 闂傚倸鍊搁崐椋庣矆娓氣偓楠炲鏁撻悩鍐蹭画闂佹寧娲栭崐鎼佸垂閸岀偞鐓熼柕蹇嬪灪閺嗏晠鏌涘Δ浣稿摵闁哄矉缍侀獮瀣晲閸涘懏鎹囬弻锝夊箳閺囥劌娈銈庡弨濞夋洟骞戦崟顒傜懝妞ゆ牗鑹炬竟鍫熶繆閻愵亜鈧洜鎹㈤崼銉ョ？闁汇垻顭堥拑鐔哥箾閹寸們姘跺几鎼淬劍鐓欐い鏍ㄥ嚬濞堢姴霉濠婂懎浠遍柛鈹惧亾濡炪倖甯掔€氼厼鈽夎閳ь剚顔栭崰鏍ㄦ櫠鎼达絽鍨濋悗锝庝憾閸氬鏌涢妷顖滃埌濞存粓绠栭弻銊モ攽閸℃せ鍋撻悷鎵虫瀺闁糕剝菧娴?
            getEventProcessorInternal().processSelectionChanged(null, event); // 缂傚倸鍊搁崐鎼佸磹閻戣姤鍤勯柤绋跨仛閸欏繑銇勯幘鍗炵仼缁炬儳顭烽弻鐔煎礈瑜忕敮娑㈡煟閹惧瓨绀嬮柡灞糕偓鎰佸悑闁告劑鍔岄‖瀣節閳封偓鐏炲ジ鍋楅梺鍝勭焿缂嶄焦淇婇崼鏇炲窛妞ゆ挆鍌滅＞闂傚倷娴囬鏍窗閺嶎偄顥氭い鎾卞灩閺嬩焦銇勯弴妤€浜惧銈冨灪閻熲晛鐣峰鍡╂濠德ゅ皺閸忔ê顫忕紒妯诲闁告稑锕ラ崕鎾斥攽閳藉棗浜濇い銊ワ工閻ｇ兘骞囬悧鍫濅画闂備緡鍙忛梽鍕偓闈涚焸濮婅櫣绮欓幐搴㈡嫳缂備礁顑嗙敮妤呭礆婵犲洤绠绘い鏃囨娴狀垶姊虹拠鈥冲箺閻㈩垱甯楁穱濠冪鐎ｎ偆鍘搁梺绯曞墲椤ㄥ牏绮堥崬姒
            
            // 闂傚倸鍊搁崐鎼佸磹妞嬪孩顐介柨鐔哄Т绾惧鏌涘☉鍗炲季婵炲皷鏅犻弻鏇熺箾閻愵剚鐝曢梺绋款儏閸婂潡寮诲澶婄厸濞达絽鎲″▓顓烆渻閵堝棙绀嬪ù婊冪埣瀵鏁愰崨鍌滃枛瀹曟宕楅崗鑲╂闂傚倷鑳剁涵鍫曞疾濠靛洨绠鹃柍褜鍓熼弻鈥崇暆鐎ｎ剛袦闂佺硶鏅换婵嗙暦閹烘埈娼╅柛娆惿戝Ο濠囨⒒閸屾瑦绁版い鏇熺墵瀹曡瀵煎銈呮喘濡啫鈽夊顓燁啎?
            for (Consumer<SelectionState> listener : selectionChangeListeners) {
                try {
                    listener.accept(state);
                } catch (Exception e) {
                    LOGGER.warn("[SelectionManager] Selection change listener threw an exception", e);
                }
            }
        }
    }

    private static @NotNull SelectionChangedEvent getSelectionChangedEvent(SelectionState state) {
        Set<BlockPos> addedBlocks = new HashSet<>(); // 缂傚倸鍊搁崐鎼佸磹閻戣姤鍤勯柤绋跨仛閸欏繑銇勯幘鍗炵仼缁炬儳顭烽弻鐔煎礈瑜忕敮娑㈡煟閹惧瓨绀嬮柡灞糕偓鎰佸悑闁告劑鍔岄‖瀣節閳封偓鐏炲ジ鍋楅梺鍝勭焿缂嶄焦淇婇崼鏇炲窛妞ゆ挆鍌滅＞闂傚倷娴囬鏍窗閺嶎偄顥氭い鎾卞灩閺嬩焦銇勯弴妤€浜惧銈冨灪閻熲晛鐣峰鍡╂濠德ゅ皺閸忔ê顫忛搹瑙勫珰闁哄被鍎洪埀顒侇殕缁绘繈鍩€椤掑嫭鐒肩€广儱鎳愰敍娑㈡⒑闂堟稓澧曢柟宄邦儔閹鎳滈悙閫涚盎闂佸搫绉查崝搴ㄥ煀閺囥垺鐓曢幖杈剧到閺嬫盯鏌″畝瀣瘈鐎规洘锕㈡俊鎼佹晜娣囧崬浜归梻鍌欑劍閹爼宕愰弴鈶哄洭鎮界粙璺ㄧ暫閻熸粎澧楃敮妤呭箚閻愮儤鐓熼柣鏂挎惈椤ｅジ鏌ｈ箛鎾搭棦婵﹦绮幏鍛矙鐠恒劑鐛撶紓鍌欑贰閸犳骞愰幖浣瑰仼闁绘垼濮ら弲鏌ユ煕濞戞ê鈧宕伴弽褏鏆︽い鎰剁畱缁€瀣⒒閸喓鈯曟い?
        Set<BlockPos> removedBlocks = new HashSet<>(); // 缂傚倸鍊搁崐鎼佸磹閻戣姤鍤勯柤绋跨仛閸欏繑銇勯幘鍗炵仼缁炬儳顭烽弻鐔煎礈瑜忕敮娑㈡煟閹惧瓨绀嬮柡灞糕偓鎰佸悑闁告劑鍔岄‖瀣節閳封偓鐏炲ジ鍋楅梺鍝勭焿缂嶄焦淇婇崼鏇炲窛妞ゆ挆鍌滅＞闂傚倷娴囬鏍窗閺嶎偄顥氭い鎾卞灩閺嬩焦銇勯弴妤€浜惧銈冨灪閻熲晛鐣峰鍡╂濠德ゅ皺閸忔ê顫忛搹瑙勫珰闁哄被鍎洪埀顒侇殕缁绘繈鍩€椤掑嫭鐒肩€广儱鎳愰敍娑㈡⒑闂堟稓澧曢柟宄邦儔閹鎳滈悙閫涚盎闂佸搫绉查崝搴ㄥ煀閺囥垺鐓曢幖杈剧到閺嬫盯鏌″畝瀣瘈鐎规洘锕㈡俊鎼佹晜娣囧崬浜归梻鍌欑劍閹爼宕愰弴鈶哄洭鎮界粙璺ㄧ暫閻熸粎澧楃敮妤呭箚閻愮儤鐓熼柣鏂挎惈椤ｅジ鏌ｈ箛鎾搭棦婵﹦绮幏鍛矙鐠恒劑鐛撶紓鍌欑贰閸犳骞愰幖浣瑰仼闁绘垼濮ら弲鏌ユ煕濞戞ê鈧宕伴弽褏鏆︽い鎰剁畱缁€瀣⒒閸喓鈯曟い?
        return new SelectionChangedEvent(
            null, // 缂傚倸鍊搁崐鎼佸磹閻戣姤鍤勯柤绋跨仛閸欏繑銇勯幘鍗炵仼缁炬儳顭烽弻鐔煎礈瑜忕敮娑㈡煟閹惧瓨绀嬮柡灞糕偓鎰佸悑闁告劑鍔岄‖瀣節閳封偓鐏炲ジ鍋楅梺鍝勭焿缂嶄焦淇婇崼鏇炲窛妞ゆ挆鍌滅＞闂傚倷娴囬鏍窗閺嶎偄顥氭い鎾卞灩閺嬩焦銇勯弴妤€浜惧銈冨灪閻熲晛鐣峰鍡╂濠德ゅ皺閸忔ê顫忕紒妯诲闁告稑锕ラ崕鎾斥攽閳藉棗浜濇い銊ワ工閻ｇ兘骞囬悧鍫濅画闂備緡鍙忛梽鍕偓闈涚焸濮婅櫣绮欓幐搴㈡嫳缂備礁顑嗙敮妤呭礆婵犲洤绠绘い鏃囨娴狀垶姊虹拠鈥冲箺閻㈩垱甯楁穱濠冪鐎ｎ偆鍘搁梺绯曞墲椤ㄥ牏绮堥崬姒
                state, addedBlocks, removedBlocks);
    }

    // ========== Getters ==========

    public SelectionTool getCurrentTool() {
        return currentTool;
    }

    public SelectionRegistry getRegistry() {
        return registry;
    }

    public SelectionState getCurrentSelection() {
        return SelectionState.of(selectionSet.asUnmodifiableSet());
    }
    

    public boolean hasCurrentTool() {
        return currentTool != null;
    }

    public String getCurrentToolId() {
        return currentTool != null ? currentTool.getId() : null;
    }

    public String getCurrentToolDisplayName() {
        return currentTool != null ? currentTool.getDisplayName() : "No active tool";
    }

    /**
     * 闂傚倸鍊搁崐椋庣矆娓氣偓瀹曘儳鈧綆鍠栫壕鍧楁煙閹増顥夐幖鏉戯躬閺屻倝鎳濋幍顔肩墯婵炲瓨绮岀紞濠囧蓟濞戙垹唯妞ゆ梻鍘ч～鈺冪磽娴ｆ彃浜鹃梺绋跨灱閸嬬偤鎮¤箛鎾斀闁绘劘灏欐禒銏ゆ煕閺傝鈧牜鎹㈠┑瀣劦妞ゆ帊绀侀閬嶆煛婢跺鐏╁Δ鐘叉喘濮婅櫣鈧湱濮甸妴鍐煟閹虹偤妾€垫澘瀚板畷鐔碱敍濞戞艾骞嶉梻鍌氼煬閸撴俺銇愰崘顔肩劦妞ゆ帊绶″▓姗€鏌涢幒鎾崇瑲缂佺粯绻傞～婵嬵敇閻斿壊浠ч梻鍌欒兌缁垶鏁嬮悗瑙勬处閸撶喕妫?
     * 
     * @return 闂傚倸鍊搁崐鐑芥嚄閸洍鈧箓宕奸姀鈥冲簥闂佸壊鍋侀崕杈╃矆婢跺备鍋撻崗澶婁壕闂佸憡娲﹂崜娆撳礈閸愬樊娓婚柕鍫濇缁楀倿鏌ｉ幒鐐烘缂佸倸绉规俊鑸靛緞鐎ｎ剙骞堥梻渚€娼ч¨鈧紒鑼跺Г娣囧﹪鎸婃径鍡樻杸濡炪倖鏌ㄩ幖顐︽倶椤斿墽纾奸弶鍫涘妼濞搭噣鏌熼鍛偗鐎规洏鍔戦、娑橆煥閸涱噮娼撳┑鐘垫暩閸嬫盯鎮洪妸褍鍨濋悘鐐靛亾濞呯姴霉閻樺樊鍎忛柣鎺戠仛閵囧嫰骞掗崱妞惧婵犵數濮崑鎾绘⒑椤掆偓缁夊澹曠紒妯圭箚妞ゆ牗鑹鹃幃鎴炪亜閹邦亞鐭欓柡灞炬礃瀵板嫰宕卞Ο鑽ゅ絾闂備礁鎼幏瀣礈閻旂厧绠栨慨妞诲亾闁诡喗鐟╅幊婊冣枔閹稿寒妫勯梻浣藉吹婵娊鎮為敃鍌涘亗闁跨喓濮撮拑鐔兼煥濠靛棭妾х紓宥嗙墬閵囧嫰骞掗崱妞惧濠电姴鐥夐妶鍡╀哗缂備浇椴哥敮锟犲灳閿曞倸绠ｆ繝闈涙閹奉偊鏌ｆ惔銈庢綈婵炲弶绮嶇换娑㈠焵椤掑倵鍋撶憴鍕闁稿锕ら悾鐑芥偄绾拌鲸鏅ｉ梺缁樺姌鐏忔瑩顢樻總鍛娾拻闁稿本鑹鹃埀顒勵棑濞嗐垽鏁撻悩鑼紱闂佸憡娲﹂崹渚€宕堕鈧粻銉︺亜閺冨倹鍤€濞存粎鍋撻幈銊ノ熺粙鍨婵犵鈧啿鎮戦柕鍥у瀵剛鎹勯妸褜鍟嬪┑鐘殿暜缁辨洟宕楀Ο璁崇箚闁绘垼妫勫敮闂侀潧锛忛崟銊︾亞
     */
    public BlockFilterPipeline getPipeline() {
        return globalPipeline;
    }

    /**
     * 闂傚倸鍊搁崐椋庣矆娓氣偓瀹曘儳鈧綆鍠栫壕鍧楁煙閹増顥夐幖鏉戯躬閺屻倝鎳濋幍顔肩墯婵炲瓨绮岀紞濠囧蓟濞戙垹唯妞ゆ梻鍘ч～顏堟⒑缁嬫鍎嶉柛鏃€鍨垮濠氬即閻旇櫣顔曢梺鍓茬厛閸犳帡宕戦幘婢勬棃宕ㄩ鍏肩杽濠德板€х徊浠嬪疮椤栫偞鍋傛繛鎴欏灪閻撴洟鎮橀悙鎻掆挃闁活厼顑夐弻娑㈠Χ閸屾矮澹曟繝鐢靛Х閺佹悂宕戦悢鐓幬ラ悗锝庡墯瀹曞弶绻濋棃娑卞剰闁藉啰鍠栭弻娑樷槈閸楃偞鐏堢紓浣稿閸嬨倝骞冨Δ鍛櫜閹煎瓨绻冮崰姘箾鐎电校闁圭鍟块～蹇涘传閸曟嚪鍥х倞鐟滃秹鈥栭崼銉︾厽閹兼番鍨归幖鎼佹煕閺冣偓閸ㄥ灝鐣峰ú顏勭劦妞ゆ帊闄嶆禍婊堟煙閸濆嫭顥滃ù婊堢畺濮婃椽宕崟顓炩拡闂佸憡鎸婚悷鈺呭极閸愵喖顫呴柨娑樺閹虫繈姊洪柅鐐茶嫰婢ь喗銇勯弴顏嗙М妞ゃ垺娲熼弫鍐焵椤掑嫭鐓侀柛銉墯閻撱儲绻濋棃娑欘棡鐎瑰憡绻堥弻锝夋晲閸涱喗鍎撻梺瀹狀潐閸ㄥ潡骞冮埡渚囧晠妞ゆ梹鍎虫慨濂告⒒娴ｄ警鐒鹃柨鏇樺劚鐓ら柡宥庡幖閻撴繄鈧箍鍎遍ˇ顖滅不閾忣偂绻嗛柕鍫濆€告禍楣冨级閳哄倻绠為柟顔筋殜閻涱噣宕归鐓庮潛闂備礁鎽滈崰鎾寸箾閳ь剛鈧娲橀崹鍧楃嵁濡吋瀚氶柤纰卞墾缁卞弶绻濋悽闈涱潚闁告侗鍘烘竟鏇㈡⒑閸濆嫭鍣介柛瀣枔濡叉劙骞樼€涙ê顎撻梺鍛婄箓鐎氱兘鍩€椤掍焦灏电紒杈ㄥ笧缁辨帒螣閼测晝鏆紓?= 闂傚倸鍊搁崐鐑芥嚄閸洍鈧箓宕奸姀鈥冲簥闂佸壊鍋侀崕杈╃矆婢舵劖鐓欓弶鍫濆⒔閻ｈ京鐥幆褎鍋ラ柡宀€鍠撶槐鎺楀閻樺磭浜堕梻浣虹帛鐢偟鍒掗鐐茬疄闁靛鍎欓悢鍏兼優闁谎冩憸缁€濠勭磽閸屾瑨鍏屽┑顔炬暬閹囨偐鐠囪尪鎽曢梺闈涱焾閸庮喖危閸喍绻嗘い鏍ㄧ箓娴滅懓霉閻撳孩鍠樻慨?pipeline.test 闂傚倸鍊峰ù鍥х暦閸偅鍙忛柡澶嬪殮瑜版帒纾奸柣鎰絻閸嬪秹姊洪幆褏绠版繝鈧潏銊р枖鐎广儱顦伴悡鐔兼煛閸屾稑顕滈柟鍙夋倐閺屽秹鎮烽幍顔э絿绱掔紒妯肩疄婵☆偄鍟埥澶愬礃閹绘帩娼┑鐘殿暯閸撴繆銇愰崘顔藉亱闁规崘顕ч拑?
     */
    public BlockFilter getEffectiveBlockFilter() {
        return globalPipeline::test;
    }

    /**
     * 闂傚倸鍊搁崐椋庣矆娓氣偓瀹曘儳鈧綆鍠栫壕鍧楁煙閹増顥夐幖鏉戯躬閺屻倝鎳濋幍顔肩墯婵炲瓨绮岀紞濠囧蓟濞戙垹唯妞ゆ梻鍘ч～顏堟⒑缁嬫鍎嶉柛鏃€鍨垮濠氬即閻旇櫣顔曢梺鍓茬厛閸犳帡宕戦幘婢勬棃宕ㄩ鍏肩杽濠德板€х徊浠嬪疮椤栫偛鐓曢柟鐑橆殕閻撴洟鏌曟径妯虹仯闁告帗婢橀湁婵犲﹤鐗忛悾娲煛?BlockFilterPipeline 闂傚倸鍊搁崐鐑芥倿閿曞倹鍎戠憸鐗堝笒缁€澶屸偓鍏夊亾闁逞屽墴閸┾偓妞ゆ帊绀侀幖鎼佹煕閺冣偓閸ㄥ灝鐣峰ú顏勭劦妞ゆ帊闄嶆禍婊堟煙閸濆嫭顥滃ù婊堢畺濮婃椽宕崟顓炩拡闂佸憡鎸婚悷鈺呭极閸愵喖顫呴柨娑樺閹虫繈姊洪柅鐐茶嫰婢ь喗銇勯弴顏嗙М妞ゃ垺娲熼弫鍐焵椤掑嫭鐓侀柛銉墯閻撳繘鐓崶褝鏀绘繛鍛嚇閺岀喖顢欓懡銈囩崲濠殿喖锕︾划顖滅箔閻旂厧鐐婄憸宥夛綖椤忓牊鈷戦柛锔诲弾閻掗箖鏌ｉ弽褋鍋㈢€规洘妞介崺鈧い鎺嶉檷娴滄粓鏌熼崫鍕棞濞存粌澧界槐鎾存媴閸撳弶歇濠电偛顦伴惄顖炲春閵忋倕绠婚悹鍥皺椤撴椽姊洪幐搴㈢５闁稿鎸剧槐鎺楀焵椤掑嫬閱囬柣鏃傜節缁ㄥ姊洪崫鍕犻柛鏂块叄閸╁﹪寮撮姀锛勫幍闂佺粯鍨堕崹婵嬪箟妤ｅ啯鐓涢悘鐐靛亾缁€瀣偓瑙勬礀瀹曨剝鐏冮梺閫炲苯澧撮柛鈹惧亾濡炪倖宸婚崑鎾淬亜椤撶姴鍘寸€规洘妞介幃娆撳传閸曨偄鏁ゆ俊鐐€栭崝鎴﹀磹閹惧墎绠斿鑸靛姈閳锋垿鎮归幁鎺戝闁哄鏌ㄩ埞鎴︻敊閹稿海褰х紓?= 闂傚倸鍊搁崐鐑芥嚄閸洍鈧箓宕奸姀鈥冲簥闂佸壊鍋侀崕杈╃矆婢舵劖鐓欓弶鍫濆⒔閻ｈ京鐥幆褎鍋ラ柡宀€鍠撶槐鎺楀閻樺磭浜堕梻浣虹帛鐢偟鍒掗鐐茬疄闁靛鍎欓悢鍏兼優闁谎冩憸缁€濠勭磽閸屾瑨鍏屽┑顔炬暬閹囨偐鐠囪尪鎽?
     */
    public BlockFilterPipeline getEffectiveFilterPipeline() {
        return globalPipeline.clone();
    }

    // =====================================================
    // 濠电姷顣藉Σ鍛村磻閹捐泛绶ゅù鐘差儏閻ゎ喗銇勯弽顐粶闁?闂傚倸鍊搁崐鎼佸磹閹间礁纾归柟闂寸劍閸嬪鏌涢弴銊ョ仩闁搞劌鍊块弻褑绠涢幘鍐茶緟闂佺顑嗛幐鎼侊綖濠靛鏁嗗璺猴工婢瑰孩淇婇妶鍥ラ柛瀣〒閹广垹顫滈埀顒勭嵁閹邦厾绡€闁告劑鍔庣粣鐐烘煟韫囨洖浠ч柛瀣尵濞嗐垺瀵肩€涙ǚ鎷绘繛杈剧到閹诧繝骞嗛崼銉︾厱闁绘洑绀佹禍浼存煙椤斿搫鍔滅紒杞扮矙楠炴牠鎮欓埡浣峰闂佺鐬奸崑娑㈡偂濞戙垺鐓曢柟鑸妽濞呭懘鏌?(v4.9)
    // =====================================================

    public void beginFaceResize(Box baseBounds, int faceIndex) {
        if (baseBounds == null) {
            cancelFaceResize();
            return;
        }

        activeResizeBaseBounds = normalizeBlockAlignedBox(baseBounds);
        activeResizePreviewBounds = activeResizeBaseBounds;
        activeResizeFaceIndex = faceIndex;
        activeResizeOffset = 0.0;
    }

    public void previewFaceResize(int faceIndex, double offset) {
        if (activeResizeBaseBounds == null || activeResizeFaceIndex == null) {
            Box currentBounds = getCurrentBounds();
            if (currentBounds == null) {
                return;
            }
            beginFaceResize(currentBounds, faceIndex);
        }

        if (activeResizeFaceIndex == null) {
            return;
        }

        if (!activeResizeFaceIndex.equals(faceIndex)) {
            beginFaceResize(activeResizeBaseBounds != null ? activeResizeBaseBounds : getCurrentBounds(), faceIndex);
        }

        activeResizeOffset = offset;
        activeResizePreviewBounds = adjustBounds(activeResizeBaseBounds, activeResizeFaceIndex, activeResizeOffset);
    }

    public void applyFaceResize(int faceIndex, double offset) {
        if (activeResizeBaseBounds == null || activeResizeFaceIndex == null) {
            Box currentBounds = getCurrentBounds();
            if (currentBounds == null) {
                return;
            }
            beginFaceResize(currentBounds, faceIndex);
        }

        previewFaceResize(faceIndex, offset);

        if (activeResizePreviewBounds == null) {
            cancelFaceResize();
            return;
        }

        // 闂傚倸鍊风粈渚€骞栭锕€鐤柣妤€鐗婇崣蹇撐旈敐鍛灓闁轰礁锕弻鐔告綇閸撗呮殸闂佸憡鐟ラ敃銉╁Φ閸曨垰鍐€闁靛ě灞炬闂備胶顭堟鎼佹晝椤忓牆钃熸繛鎴炃氬Σ鍫熺箾閸℃绠冲ù婊€鍗冲娲偂鎼达絼绮甸梺鎼炲妼閻忔繆鐏嬮梺鍛婂姦閸犳宕愭搴ｆ／闁绘鐓堕幋锕€鐤鹃柣鎰ゴ閺€鑺ャ亜閺冨倸宓嗛柟瀛樼箥濞兼牜鎲搁悧鍫濈瑨闁藉啰鍠栭弻锝夊籍閸屾艾浠橀梻浣斤骏閸婃牗绌辨繝鍥ч柛婊€绀侀崜宕囩磽娴ｆ彃浜炬繝銏ｅ煐閸旀牠鍩涢幋鐐簻闁哄啫娲﹂ˉ澶愭煟韫囨搫鍔熺紒杈ㄥ笧缁辨帒螣閸濆嫭鎳欓梻浣筋嚃閸犳宕曢幎钘夌厺閹兼番鍔岀粻锝夋煟閹邦剛鎽犳い鎾崇秺濮婄粯鎷呴悜妯烘畬濡炪倖娲﹂崣鍐嚕缂佹ê绶為柟閭﹀幖閸擃參姊虹紒妯烩拻闁告鍥у嚑濞撴埃鍋撻柡灞稿墲瀵板嫮鈧綆浜炴禒鎼佹⒑缁嬪尅鍔熼柡浣割煼瀵鏁愭径濞⑩晠鏌曟径鍫濆姶濞寸姴銈搁弻锝嗘償閿涘嫪绮甸梺鎸庢磸閸ㄥ綊鎮鹃悜钘夌濞达絾褰冩禍楣冩⒒閸喓鈯曢柛鐔哄仧閻ヮ亞绱掗～顓㈠仐闂佽鍠楅…鍫㈢不濞戙垹绠婚悗娑櫭崜鍨繆?
        emptySelectionBounds = copyBox(activeResizePreviewBounds);

        rebuildSelectionFromBounds(activeResizePreviewBounds);
        notifySelectionChanged();
        
        // 闂傚倸鍊搁崐椋庣矆娓氣偓楠炴牠顢曢埛姘そ婵¤埖寰勭€ｎ亙妲愰梻渚€娼ц墝闁哄懏鐩幏?Gizmo 婵犵數濮烽弫鎼佸磻閻樿绠垫い蹇撴缁躲倝鏌ｉ敐鍛伇闁活厽鎹囬弻娑㈩敃閿濆棛顦ㄩ梺绋款儛娴滎亪寮诲☉銏犵労闁告劕澧介崝宄邦渻閵堝倹娅囬柛蹇旓耿瀵寮撮悢椋庣獮闂佸壊鍋呯换鍌炩€栫€ｎ亶娓婚柕鍫濇噽瀹€鎼佹煕鐎ｎ偅宕屾慨濠傤煼瀹曟帒顫濋钘変壕闁归棿绀佺粻鐘诲箹鏉堝墽绋荤€规洘鐓￠弻鐔告綇閸撗呮殸闂佽棄鍟伴崰搴ㄥ煘閹达附鍋愰柛娆忣槸椤︹晠姊虹粙鍧楊€楃紒澶婄秺瀵鈽夐姀鐘插祮闂侀潧顭堥崕铏濮樿埖鈷戠紒瀣儥閸庢劙鏌熷宀婂殭妞ゆ洏鍎靛畷鐔碱敆閸屾粎妲囬梻浣侯焾閻ジ宕戦悙渚晩闁告劑鍔夐弨浠嬫煟閹邦厽缍戦柣蹇ョ畵閺岀喓浜搁弽銊︾彋閻庤娲忛崹浠嬪箠閺嶎厼鐓涢柛鎰典簻椤?
        updateGizmoPosition();
        
        cancelFaceResize();
    }

    public void cancelFaceResize() {
        activeResizeBaseBounds = null;
        activeResizePreviewBounds = null;
        activeResizeFaceIndex = null;
        activeResizeOffset = 0.0;
    }

    public boolean isFaceResizeActive() {
        return activeResizeBaseBounds != null;
    }

    public Box getResizePreviewBounds() {
        return activeResizePreviewBounds;
    }

    public boolean isBoundsGizmoMoveActive() {
        return activeBoundsGizmoMovePreviewBounds != null;
    }

    public Box getBoundsGizmoMovePreviewBounds() {
        return activeBoundsGizmoMovePreviewBounds;
    }

    public void setBoundsGizmoMovePreviewBounds(Box box) {
        activeBoundsGizmoMovePreviewBounds = normalizeBlockAlignedBox(box);
    }

    public void clearBoundsGizmoMovePreviewBounds() {
        activeBoundsGizmoMovePreviewBounds = null;
    }

    public Box getResizeBaseBounds() {
        return activeResizeBaseBounds;
    }

    private void rebuildSelectionFromBounds(Box bounds) {
        if (bounds == null) {
            return;
        }

        Box alignedBounds = normalizeBlockAlignedBox(bounds);
        emptySelectionBounds = copyBox(alignedBounds);

        selectionSet.clear();
        World world = MinecraftClient.getInstance() != null ? MinecraftClient.getInstance().world : null;
        if (world == null) {
            return;
        }

        int minX = (int) alignedBounds.minX;
        int minY = (int) alignedBounds.minY;
        int minZ = (int) alignedBounds.minZ;
        int maxX = (int) alignedBounds.maxX - 1;
        int maxY = (int) alignedBounds.maxY - 1;
        int maxZ = (int) alignedBounds.maxZ - 1;

        if (maxX < minX || maxY < minY || maxZ < minZ) {
            return;
        }

        // Bounds Gizmo resize闂傚倸鍊烽悞锔锯偓绗涘懐鐭欓柟鐑橆殕閸ゅ矂鏌熺憴鍕濞存粌婀遍幉鍛婃償閿濆洨鐓旈梺鍛婎殘閸嬫劙寮ㄦ禒瀣厱妞ゆ劑鍊曢弸鎴︽煟閿濆骸澧存慨濠傤煼瀹曟帒顫濋崡鐐╁彙闂備胶顭堥鍥窗閺嶎厼鏄ラ柣鎰惈閸愨偓閻熸粍绮岄…鍥煛閸涱喚鍘搁梺鍛婂姧缁茶姤绂嶆ィ鍐┾拺闁告繂瀚悘閬嶆煕閻樺磭澧柣?
        selectNonAirBlocks(world, minX, maxX, minY, maxY, minZ, maxZ);
    }

    /**
     * 闂?闂傚倸鍊烽悞锕€顪冮崹顕呯劷闁秆勵殔缁€澶愭倵閿濆骸澧插┑?BOUNDS Gizmo 濠电姷鏁搁崑鐘诲箵椤忓棛绀婇柍褜鍓氱换娑欏緞鐎ｎ偆顦伴悗娈垮櫘閸嬪﹥淇婇懜闈涚窞閻庯綆鍋呴悵顐ｇ節濞堝灝鏋熼柨鏇楁櫊瀹曘垽宕楅悡搴″濠电姷鏁搁崑鐐哄垂閸洖绠伴柟缁㈠枛绾惧鏌熼悙顒佺伇婵℃彃鐗撻弻鐔煎垂椤斿吋娈ㄧ紓浣靛姂椤ユ挾妲愰幘鎰佸悑闁告粈绀侀崜宕囩磽娓氬洤鏋熸俊顐㈠暣閵嗕礁鈽夊鍡樺兊濡炪倖甯掗崐褰掑煝婢舵劖鈷掑ù锝堫潐閸嬬娀鏌涙惔銊ゆ喚妞ゃ垺宀搁、姗€鎮樼紒妯汇仢鐎规洏鍔戝鍫曞箣閻橀潧骞€濠电姷顣藉Σ鍛村垂閹跺鈧焦绻濋崟顓犵劶闁诲函缍嗛崰妤呭煕閹寸偑浜滈柟鎵虫櫅閻掔儤淇婇崣澶嬪€愰柟顔筋焾缁犳盯鏁愰崨顖欐闂備浇妗ㄧ粈浣虹矓閻熸壆鏆﹂柣鎾崇岸閺€浠嬫煕閳╁啰鎳勯柍璇差樀濮婄粯鎷呴崨濠傛殘闂佸憡鍨电紞濠傜暦閹达箑宸濇い鏃囧Г閻濈兘鎮楅獮鍨姎妞わ富鍨抽埀顒佽壘椤︻垶鈥︾捄銊﹀磯濞撴凹鍨辨缂傚倷绀侀ˇ顖烆敋椤撶姵顫曢柟鎹愵嚙缁€鍐煙椤栧棗瀚ぐ鑼磽閸屾瑦绁板鏉戞憸閹广垽宕煎┑鍫熸闂佺粯顭堥褍顔忓┑鍥ヤ簻闁哄啫鍊甸幏鈥趁归悩鎻掆挃缂佽鲸鎸婚幏鍛村传閵壯傜礃闂備胶顭堢花娲磹濠靛绠氶柛鎰靛枟閸嬨劑鏌涘☉姗堟敾婵炲懏鐗楃换婵嬪閿濆棛銆愰梺缁橆殔閸熸潙鐣?
     *
     * <p>婵犵數濮烽弫鎼佸磻濞戔懞鍥敇閵忕姷顦悗骞垮劚椤︻垳绮堥崼婢濆綊鎮℃惔锝嗘喖闂佸搫鎷嬮崜姘跺箞閵娿儙鐔兼惞閻у摜绀婄紓鍌欒兌婵绱炴繝鍌ゆ綎婵炲樊浜滅粻鐢告煙閻戞ê鐒炬繛鍫幘缁辨挻鎷呯拠鈩冪暥濡炪倧绠撴禍鍫曠嵁韫囨侗鏁冮柨鏇楀亾缂佲偓閸愨斂浜滈煫鍥ㄦ尰閸ｇ儤绻?{@link #updateGizmoPosition()}闂傚倸鍊烽悞锔锯偓绗涘懐鐭欓柟杈鹃檮閸ゆ劖銇勯弽顐粶缂佺姵鑹鹃妴鎺戭潩閿濆懍澹曢柣搴ゎ潐濞叉﹢鎳濇ィ鍐ㄧ厺閹兼番鍔岀粻娑欍亜閹烘垵鈧摜绱為崟顖涒拻濞达絿鍎ら崵鈧梺鎼炲灪閻擄繝宕洪埀顒併亜閹烘垵鈧悂寮搁弮鍌滅＜闁绘ê纾晶杈╃磼鏉堛劌绗ч柍褜鍓ㄧ紞鍡樼閸洖纾块幖娣妽閻撶娀鏌涢…鎴濅簻闁诲骏绠撻幃妤呮偨闂堟稑浠樺銈庡亝缁诲牓銆佸Δ鍛劦妞ゆ帒瀚粈鍐煃瑜滈崜姘辨崲濠靛顫呴柨婵嗘閵嗘劗绱撴担鍓叉Ц缂傚秴锕ら悾宄扮暦閸モ晝鐓撳┑鐐叉閸庡啿鈻撳Ο鑲╃＝濞达絾绁撮崑鎾绘惞椤愵澀绨紌mo闂?
     * 闂傚倷娴囬褏鑺遍懖鈺佺筏缂備焦顭囬悵鍫曟煕椤愮姴鍔氶柛姘贡閹茬顓奸崼顐ｆ瘞闂傚倸顭崑鍕洪敃鈧灋闊洦绋戠壕鑽ゆ喐閺冨牆钃熼柨鐔哄Т闁卞洦鎱ㄥ鍡楀幐濠㈣娲栭埞鎴︽偐椤旇偐浼囬梺绯曟櫆閻楁洟锝炲┑瀣╅柕鍫濇处濡测偓闂傚倸鍊风粈渚€骞夐敓鐘茶摕闁挎繂顦粈澶愭倵閿濆骸澧伴柛妤佸哺閺岀喓绱掗姀鐘崇亪闂佸憡鍔忛崑鎾剁磽閸屾瑧鍔嶆い銊ヮ樀婵℃挳鍩€椤掑嫭鐓曢悗锝庡亝鐏忎即鏌熷畡鐗堝殗闁诡喚鍏橀獮宥夘敊閼测晝小闂傚倸鍊风粈浣虹礊婵犲洤缁╅梺顒€绉撮崹鍌涚節闂堟侗鍎愰柛銈呯墦閺岀喐娼忛崜褏鏆犲┑鈽嗗亝钃遍柕鍥у楠炴﹢寮堕幋顓燁棥闂?/p>
     */
    public void rebuildSelectionFromBoundsForBoundsGizmo(Box bounds) {
        if (bounds == null) {
            return;
        }

        Box alignedBounds = normalizeBlockAlignedBox(bounds);
        emptySelectionBounds = copyBox(alignedBounds);


        selectionSet.clear();
        World world = MinecraftClient.getInstance() != null ? MinecraftClient.getInstance().world : null;
        if (world == null) {
            SelectionEvents.fireChanged(SelectionChangeType.SELECTION_CLEARED);
            return;
        }

        int minX = (int) alignedBounds.minX;
        int minY = (int) alignedBounds.minY;
        int minZ = (int) alignedBounds.minZ;
        int maxX = (int) alignedBounds.maxX - 1;
        int maxY = (int) alignedBounds.maxY - 1;
        int maxZ = (int) alignedBounds.maxZ - 1;

        if (maxX < minX || maxY < minY || maxZ < minZ) {
            SelectionEvents.fireChanged(SelectionChangeType.SELECTION_CLEARED);
            return;
        }

        // Bounds Gizmo resize闂傚倸鍊烽悞锔锯偓绗涘懐鐭欓柟鐑橆殕閸ゅ矂鏌熺憴鍕濞存粌婀遍幉鍛婃償閿濆洨鐓旈梺鍛婎殘閸嬫劙寮ㄦ禒瀣厱妞ゆ劑鍊曢弸鎴︽煟閿濆骸澧存慨濠傤煼瀹曟帒顫濋崡鐐╁彙闂備胶顭堥鍥窗閺嶎厼鏄ラ柣鎰惈閸愨偓閻熸粍绮岄…鍥煛閸涱喚鍘搁梺鍛婂姧缁茶姤绂嶆ィ鍐┾拺闁告繂瀚悘閬嶆煕閻樺磭澧柣?
        selectNonAirBlocks(world, minX, maxX, minY, maxY, minZ, maxZ);

        // 闂傚倸鍊搁崐椋庢閿熺姴纾婚柛鏇ㄥ瀬閸ヮ剦鏁嶆繝濞惧亾闁绘帒锕ラ妵鍕冀椤愵澀娌梺缁樻尭閸婂鍩€椤掆偓缁犲秹宕曢柆宥呯疇闁归偊鍠楅～鏇㈡煥閺囩偛鈧綊鎮￠弴鐔稿弿婵妫楁晶鎾煕濞嗗繐顏紒缁樼洴楠炴﹢宕樺顔芥闂備胶顢婄亸娆愭櫠濡ゅ懎绠柛娑卞灣妞规娊鎮楅敐搴濈凹闁哄棗绻戠换婵嬫偨闂堟稐娌梺鐟版憸椤牓顢氶敐澶婇唶闁哄洨鍠庢禍妤呮煟鎼搭垳绉甸柛鎾寸〒婢规洘绂掔€ｎ偆鍘甸梺璇″瀻閸滃啰绀婇梻浣告贡閺咁偅鎱ㄩ幘顔光偓锕傚锤濡も偓缁犳艾霉閸忓吋缍戦柟鐣屾暬濮婃椽宕崟顒€娅￠梺绋挎捣閺佽顕ｉ銏╁悑闁搞儻闄勯崟鍐⒑閸忛棿鑸柛搴ㄤ憾瀹曟粓濡搁埡鍌楁嫼闂佸憡绋戦敃銈囩箔濮樿埖鐓熼柣鏃€娼欓崝銉╂煏閸ャ劌濮嶇€殿喖顭锋俊鐑芥晝閳ь剙鈻撻幋锔解拺闁兼亽鍎嶉鍩跺洭顢涘В鎸庡笚瀵板嫰骞囬鐘插箺?闂傚倸鍊搁崐椋庢閿熺姴纾婚柛鏇ㄥ瀬閸ヮ剦鏁嶆繝濞惧亾闁绘帒锕ラ妵鍕冀閵娿儳鍔伴梺鍝勭焿缁犳捇寮诲澶婄厸濞达絽鎲″▓鑼磽娴ｉ缚妾搁柛銊ョ埣瀵鏁撻悩鑼紲濠电娀娼уΛ娑㈠礉閻戣姤鈷戦梺顐ゅ仜閼活垶宕㈤崨濠佺箚闁绘劖娼欑粭褏绱掗鍛箺鐎垫澘瀚悾婵嬪焵椤掑嫭鍎楁繛鍡樻尰閻撴洟鏌熼柇锕€鐏犻柣銊︽そ閺?闂傚倸鍊烽悞锕傛儑瑜版帒绀夌€光偓閳ь剟鍩€椤掍礁鍤柛銊ョ埣閺佹劙鎮欑喊妯轰壕闁挎繂楠告晶顖炴煕閻樺弶顥滄い顓℃硶閹瑰嫰鎼圭憴鍕潊闂備線鈧偛鑻晶顕€鏌涢悢鍛婂唉妤?
        invalidateRendererCache();

        if (selectionSet.isEmpty()) {
            SelectionEvents.fireChanged(SelectionChangeType.SELECTION_CLEARED);
        } else {
            SelectionEvents.fireChanged(SelectionChangeType.SELECTION_UPDATED);
        }

        // 闂傚倷娴囧畷鍨叏瀹曞洦濯奸柡灞诲劚閻ら箖鏌ｅΟ鐑樷枙闁绘帟妫勯湁闁稿繐鍚嬬紞鎴犵磼閻欌偓閸ㄥ爼寮婚垾鎰佸悑闁告劑鍔岄‖鍫濐渻閵堝懐绠伴柕鍫熸倐瀵鏁愭径濠勫幐闂佺鏈銊︾閹绢喗鈷戦悹鍥ｂ偓宕囦哗濡炪倧绠撳褔鎮鹃悜钘夌闁芥ê锛夐埡鍛厪闁割偅绻冨婵囦繆閹绘帞绠绘慨濠冩そ閹剝鎯旈敐鍡欌偓顔界節濞堝灝鏋旈柛濠冪箓椤曪綁顢曢妷锝勬睏闂佸湱鍎ら崹褰捤囬锔解拺闁告繂瀚峰Σ鎼佹煟韫囨梻绠樼紒杈╁仦缁楃喖鍩€椤掑嫬钃熸繛鎴欏灩閸愨偓闂侀潧臎閸愮偓顥夌紓鍌氬€峰ù鍥ㄣ仈閹间焦鍋￠柨鏂垮⒔閻瑥顭跨捄渚叕闁告艾顑夐弻娑㈠煛閸屾凹鍤嬪┑鐐跺皺閸犲酣鎮鹃悜鑺ユ櫜濠㈣泛锕﹂悿鍛節闂堟侗妲洪柣婵愭憻teGizmoPosition闂傚倸鍊烽悞锔锯偓绗涘懐鐭欓柟杈鹃檮閸庢鏌涚仦鍓р槈妞ゆ洟浜堕弻宥夊传閸曨剙娅ｇ紓浣插亾闁稿本澹曢崑鎾荤嵁閸喖濮庡┑鈽嗗亝椤ㄥ﹪骞冮棃娑掓闁靛骏绱曢崢鐢告⒒娴ｅ摜浠㈡い鎴濇嚇閹ɑ绻濋崶銊у幘闂佸壊鐓堥崑鍕倶鐎电硶鍋撳▓鍨珮闁告挾鍠栭妴浣割潨閳ь剚淇婂宀婃Ь濡?
        notifySelectionChanged();
    }

    private void selectNonAirBlocks(World world, int minX, int maxX, int minY, int maxY, int minZ, int maxZ) {
        int remaining = SelectionLimits.remaining(selectionSet.size());
        List<BlockPos> added = new ArrayList<>();
        scan:
        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if (added.size() >= remaining) break scan;
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!world.isAir(pos)) added.add(pos);
                }
            }
        }
        selectionSet.addAll(added);
    }

    private Box adjustBounds(Box base, int faceIndex, double offset) {
        if (base == null) {
            return null;
        }

        Box alignedBase = normalizeBlockAlignedBox(base);
        int minX = (int) alignedBase.minX;
        int minY = (int) alignedBase.minY;
        int minZ = (int) alignedBase.minZ;
        int maxX = (int) alignedBase.maxX;
        int maxY = (int) alignedBase.maxY;
        int maxZ = (int) alignedBase.maxZ;
        int snappedOffset = snapResizeOffsetToBlocks(offset);
        int minThickness = 1;

        switch (faceIndex) {
            case 0 -> maxX = Math.max(minX + minThickness, maxX + snappedOffset);
            case 1 -> minX = Math.min(maxX - minThickness, minX - snappedOffset);
            case 2 -> maxY = Math.max(minY + minThickness, maxY + snappedOffset);
            case 3 -> minY = Math.min(maxY - minThickness, minY - snappedOffset);
            case 4 -> maxZ = Math.max(minZ + minThickness, maxZ + snappedOffset);
            case 5 -> minZ = Math.min(maxZ - minThickness, minZ - snappedOffset);
            default -> {
            }
        }

        return new Box(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private Box copyBox(Box source) {
        return source == null ? null : new Box(source.minX, source.minY, source.minZ,
                source.maxX, source.maxY, source.maxZ);
    }

    private Box normalizeBlockAlignedBox(Box source) {
        if (source == null) {
            return null;
        }

        int minX = (int) Math.floor(source.minX);
        int minY = (int) Math.floor(source.minY);
        int minZ = (int) Math.floor(source.minZ);
        int maxX = Math.max(minX + 1, (int) Math.ceil(source.maxX));
        int maxY = Math.max(minY + 1, (int) Math.ceil(source.maxY));
        int maxZ = Math.max(minZ + 1, (int) Math.ceil(source.maxZ));
        return new Box(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private int snapResizeOffsetToBlocks(double offset) {
        if (Math.abs(offset) < 0.5) {
            return 0;
        }
        return (int) Math.round(offset);
    }
    
    /**
     * 闂傚倸鍊搁崐椋庣矆娓氣偓楠炴牠顢曢埛姘そ婵¤埖寰勭€ｎ亙妲愰梻渚€娼ц墝闁哄懏鐩幏?Gizmo 婵犵數濮烽弫鎼佸磻閻樿绠垫い蹇撴缁躲倝鏌ｉ敐鍛伇闁活厽鎹囬弻娑㈩敃閿濆棛顦ㄩ梺绋款儛娴滎亪寮诲☉銏犵労闁告劕澧介崝宄邦渻閵堝倹娅囬柛蹇旓耿瀵寮撮悢椋庣獮闂佸壊鍋呯换鍌炩€栫€ｎ亶娓婚柕鍫濇噽瀹€鎼佹煕鐎ｎ偅宕屾慨濠傤煼瀹曟帒顫濋钘変壕闁归棿绀佺粻鐘诲箹鏉堝墽绋荤€规洖寮堕幈銊ヮ渻鐠囪弓澹曢梻浣虹《閺備線宕戦幘鎰佹富闁靛牆妫楅崸濠囨煕鐎ｎ偅灏伴柕鍥у閺佸倻鎷犻懠顑垮寲濠电偛鐡ㄧ划宥夊箖閸岀偑鈧礁鈽夊Ο閿嬵潔濠殿喗锕徊楣冩倶閸愨晙绻嗛柣鎰典簻閳ь剚鐗犻獮鎰偅閸愩劎锛涢梺缁樻閺呰尙鎹?
     */
    private void updateGizmoPosition() {
        // 选区不再使用几何中心 BOUNDS Gizmo；缩放由 FaceHandleManager 负责
        try {
            com.director.client.gizmo.GizmoManager gm = com.director.client.gizmo.GizmoManager.get();
            if (gm != null && gm.isActive() && gm.getContext() != null
                && gm.getContext().getType() == com.director.client.gizmo.GizmoType.BOUNDS) {
                gm.deactivate();
            }
        } catch (Exception ignored) {
        }
    }

    public void expandSelection(Axis axis, boolean isMaxFace, int delta) {
        if (selectionSet.isEmpty()) {
            LOGGER.warn("[SelectionManager] Cannot resize selection: selection is empty");
            return;
        }

        Box bounds = getCurrentBounds();
        if (bounds == null) {
            LOGGER.warn("[SelectionManager] Cannot resize selection: bounds are unavailable");
            return;
        }

        int minX = (int) bounds.minX;
        int minY = (int) bounds.minY;
        int minZ = (int) bounds.minZ;
        int maxX = (int) bounds.maxX - 1;
        int maxY = (int) bounds.maxY - 1;
        int maxZ = (int) bounds.maxZ - 1;

        emptySelectionBounds = null;

        switch (axis) {
            case X -> resizeAlong(axis, minX, maxX, minY, maxY, minZ, maxZ, isMaxFace, delta);
            case Y -> resizeAlong(axis, minY, maxY, minX, maxX, minZ, maxZ, isMaxFace, delta);
            case Z -> resizeAlong(axis, minZ, maxZ, minX, maxX, minY, maxY, isMaxFace, delta);
        }

        LOGGER.info("[SelectionManager] {}-face resize axis={} delta={} size={}",
            isMaxFace ? "max" : "min", axis.name(), delta, selectionSet.size());

        notifySelectionChanged();

        if (autoPreviewEnabled) {
            Box newBounds = getCurrentBounds();
            if (newBounds != null) {
                try {
                    ToolPreviewManager.getInstance().setPreviewBox(newBounds);
                } catch (Exception e) {
                    LOGGER.debug("[SelectionManager] Failed to update preview box after resize: {}", e.getMessage());
                }
            }
        }
    }

    private void resizeAlong(Axis axis, int min, int max, int minB, int maxB, int minC, int maxC,
                             boolean isMaxFace, int delta) {
        if (delta == 0) return;
        if (isMaxFace ? delta < 0 : delta > 0) {
            long boundary = (long) (isMaxFace ? max : min) + delta;
            selectionSet.removeIf(pos -> {
                int value = switch (axis) {
                    case X -> pos.getX();
                    case Y -> pos.getY();
                    case Z -> pos.getZ();
                };
                return isMaxFace ? value > boundary : value < boundary;
            });
            return;
        }

        int remaining = SelectionLimits.remaining(selectionSet.size());
        List<BlockPos> added = new ArrayList<>();
        int step = isMaxFace ? 1 : -1;
        long layers = Math.abs((long) delta);
        int edge = isMaxFace ? max : min;
        scan:
        for (long offset = 1; offset <= layers; offset++) {
            long next = edge + offset * step;
            if (next < Integer.MIN_VALUE || next > Integer.MAX_VALUE) break;
            int a = (int) next;
            for (int b = minB; b <= maxB; b++) {
                for (int c = minC; c <= maxC; c++) {
                    if (added.size() >= remaining) break scan;
                    added.add(switch (axis) {
                        case X -> new BlockPos(a, b, c);
                        case Y -> new BlockPos(b, a, c);
                        case Z -> new BlockPos(b, c, a);
                    });
                }
            }
        }
        selectionSet.addAll(added);
    }

    /**
     * Offset the current selection.
     */
    public void offsetSelection(BlockPos offset) {
        if (selectionSet.isEmpty()) {
            LOGGER.debug("[SelectionManager] Selection is empty, skipping offset");
            return;
        }

        Set<BlockPos> moved = new HashSet<>();

        for (BlockPos pos : selectionSet.asUnmodifiableSet()) {
            moved.add(pos.add(offset));
        }

        selectionSet.clear();
        selectionSet.addAll(moved);

        LOGGER.debug("[SelectionManager] Offset selection offset={} size={}", offset, selectionSet.size());

        notifySelectionChanged();
        updateGizmoPosition();

        if (autoPreviewEnabled) {
            Box newBounds = getCurrentBounds();
            if (newBounds != null) {
                try {
                    ToolPreviewManager.getInstance().setPreviewBox(newBounds);
                } catch (Exception e) {
                    LOGGER.debug("[SelectionManager] Failed to update preview box after offset: {}", e.getMessage());
                }
            }
        }
    }

    // =====================================================
    // 濠电姷顣藉Σ鍛村磻閹捐泛绶ゅù鐘差儏閻ゎ喗銇勯弽顐粶缂?getCurrentBounds 闂?闂傚倷娴囧畷鐢稿窗閹邦喖鍨濋幖娣灪濞呯姵淇婇妶鍛櫣缂佺姳鍗抽弻娑樷槈濮楀牊鏁惧┑鐐叉噽婵炩偓闁哄矉绲借灒闁兼祴鏅涚粭锟犳⒑缂佹ê绗╂い鏇嗗洠鈧妇鎹勯妸锕€纾梺缁樼濞兼瑦瀵奸幇鐗堚拻闁稿本纰嶉崳娲煥閺囨ê鐏茬€殿喛顕ч埥澶愬閻樻彃鏁ら柣鐔哥矊闁帮絽鐣峰畷鍥ㄥ枂闁告洦鍘鹃鏇㈡⒑閸︻厾甯涢悽顖涱殜瀹曟垿濡烽埡鍌滃幍?(v3.1)
    // =====================================================
    
    /**
     * 闂傚倸鍊搁崐椋庣矆娓氣偓瀹曘儳鈧綆鍠栫壕鍧楁煙閹増顥夐幖鏉戯躬閺屻倝鎳濋幍顔肩墯婵炲瓨绮岀紞濠囧蓟濞戙垹唯妞ゆ棁宕甸弳妤佺箾鐎涙鐭婄紓宥咃躬瀵鎮㈤悡搴ｇ暰閻熸粌绉瑰铏綇閵婏絼绨婚梺闈涚墕閹冲繘宕甸崶銊﹀弿濠电姴鍟妵婵囥亜閵忊剝绀嬪┑顔瑰亾闂佸啿鎼崐鎰版晝閸屾稓鍘介棅顐㈡处閹歌崵绮嬬€ｎ喗鐓曢柕濞垮劤閸╋絾顨ラ悙鍙夘棦鐎规洘锕㈤、娆撴嚃閳哄﹥效濠碉紕鍋戦崐鏍礉閹达箑鍨傞悹鍥у棘閻斿摜鐟归柍褜鍓欓～蹇撁洪鍕啇闂佺粯鍔栬ぐ鍐╂叏鎼粹槅娓婚柕鍫濇婢跺嫰鏌涘Ο鍨汗闁告瑥鎳樺娲川婵犲嫧妲堥梺瀹︽澘濮傜€殿喗鐓￠、妤呭礋椤掑倸骞堥梻浣瑰濡焦鎱ㄩ妶澶婃瀬缂佺儤濞婂?
     * <p>
     * 闂傚倸鍊搁崐鐑芥倿閿曗偓椤啴宕归鍛姺闂佺鍕垫當缂佲偓婢舵劖鍊甸柨婵嗛婢ф彃鈹戦鎸庣彧闁靛洤瀚伴獮鎺楀箣濠垫劒鐥梻?
     * - Gizmo 缂傚倸鍊搁崐鎼佸磹妞嬪孩顐介柨鐔哄Т閸ㄥ倿姊婚崼鐔恒€掗柡鍡畵閺岋綁濮€閵堝棙閿梺鎼炲妽缁诲啰鎹㈠☉姗嗗晠妞ゆ棁宕甸崙褰掓⒑閹肩偛鈧牕顫忔繝姘劦妞ゆ帒鍊归崵鈧柣搴㈠嚬閸樺ジ鈥﹂崹顔ョ喖鎮℃惔锝囩摌闂備胶顫嬮崟鍨暦闂佹娊鏀遍崹鍫曞Φ閸曨垰绠涢柍杞拌兌閸旀潙鈹戦垾鍐茬骇闁诡喖鍊块獮鍐ㄎ熺捄銊ф澑闂佹寧绻傞幊鎰椤撶偐鏀介柣鎰版涧鐢墎绱掔紒妯忣亪鎮鹃悜鑺ュ€荤紒娑橆儐閺咃綁姊虹紒妯荤叆闁硅姤绮忛妵?
     * - SelectionRenderer 婵犵數濮烽。钘壩ｉ崨鏉戠；闁告侗鍙庨悢鍡樹繆椤栨氨姣為柛瀣尭椤繈鎮℃惔锝勬闂備焦瀵х换鍕磻濞戙埄鏁囧┑鍌滎焾濡炶棄霉閿濆懏璐℃い鈺婂亰濮婄粯鎷呴搹骞库偓濠囨煕閹惧绠為柕鍡楀暣瀹曞崬鈽夊Ο纭风串闂佸搫顦悧鍕礉瀹ュ鐭?
     * - 闂傚倸鍊搁崐鐑芥嚄閸洍鈧箓宕奸姀鈥冲簥闂佺懓鐡ㄧ换鎰版嚀閸ф鐓曢柨鏃囶嚙楠炴牠鏌涢妸锔剧畺闁靛洤瀚伴獮鎺楀箣濠垫劒鐥俊鐐€戦崕鍗炍涘┑瀣摕鐎广儱鐗滃銊╂⒑閸涘﹥灏伴柣鈺婂灦閻涱喗寰勯幇顓炰罕闂佸壊鍋侀崹濠氬箠濠靛鈷戦梺顐ゅ仜閼活垱鏅堕幘顔界厱闁宠鍎虫禍鐐繆閻愵亜鈧牕顔忔繝姘；闁圭偓鐣禍婊堟煥閺冨浂鍤欓柣蹇ョ到闇夋繝濠傚閸婃劖銇勯姀锛勨槈闁宠棄顦埢搴ㄥ箣閻樻ǜ鍊濆缁樼瑹閳ь剙顭囬懡銈傚亾闂堟稓鐒哥€规洏鍨介幐濠冨緞閸℃鈧椽姊洪崫鍕偍闁搞劍妞介幃锟犳偄閸忚偐鍘繝鐢靛仜閻忔繈宕濆顓滀簻闊洤锕ュ▍鍛存煃鐟欏嫬鐏存い銏＄懇閹墽浠﹂幆褍鐏￠梻?
     * 
     * @return 闂傚倷娴囧畷鐢稿窗閹邦喖鍨濋幖娣灪濞呯姵淇婇妶鍛櫣缂佺姳鍗抽弻娑樷槈濮楀牊鏁惧┑鐐叉噽婵炩偓闁哄矉绲借灒闁兼祴鏅涚粭锟犳⒑缂佹ê绗╂い鏇嗗洠鈧妇鎹勯妸锕€纾梺缁樼濞兼瑦瀵奸幇鐗堚拻闁稿本纰嶉崳娲煥閺囨ê鐏茬€殿喖顭烽弫鎰緞婵炩懇鏅犻弻鏇熷緞閸繂濮舵繛瀵稿Т閵堟悂寮婚敐鍡樺劅闁挎稑瀚划鐢告⒑閹稿孩纾搁柛銊ョ秺閹箖鎮滈挊澶岊槶婵炶揪绲捐ぐ鍐╃妤ｅ啯鈷掗柛顐ゅ枔閳洟鏌涢悢鍝勪户闁汇儺浜炵槐鎺楋綖椤撱垹浠愰梻浣告惈鐞氼偊宕濆畝鍕叀濠㈣泛谩閻旂厧鍨傛い鏇炴噸缁辨柨鈹戦敍鍕杭闁稿﹥鍔欏顐︻敂閸繄鍊為悷婊冪Ч瀹曠敻骞嬪┑鍐╂杸闂佺粯顭堥婊冾啅閵夆晜鐓熸俊銈傚亾闁哥喐娼欓悾鐑藉箣閿曗偓缁犲鏌℃径瀣仼缂佹劗鍋炵换婵嬫偨闂堟刀銏ゆ煕婵犲倻浠㈤柍缁樻崌椤㈡鎷呴搹璇″晭闂備胶鎳撻顓㈠磻閻愯尙鏆﹂柛鏇ㄥ墰缁犻箖鏌涘鍐ㄦ殶缂佸鍣ｉ弻娑㈠煛閸愩劋妲愰悗娈垮枙缁瑩銆佸鈧幃娆忊枔閹稿巩銏犫攽閻樺灚鏆╅柛瀣☉铻炴繛鍡樺灦閺嗘粓鏌ｉ幇顔芥毄濞戞挸绉归弻锛勪沪鐠囨彃濮曢梺?null
     */
    public Box getCurrentBounds() {
        if (currentTool instanceof BoxSelectTool && emptySelectionBounds != null) {
            return copyBox(emptySelectionBounds);
        }
        if (selectionSet.isEmpty()) {
            return emptySelectionBounds != null ? copyBox(emptySelectionBounds) : null;
        }
        
        Box cached = selectionSet.getBoundingBox();
        
        // 闂傚倸鍊风粈渚€骞栭位鍥敃閿曗偓閻ょ偓绻濇繝鍌滃闁藉啰鍠栭弻鏇熺箾閸喖澹?Box闂傚倸鍊搁崐鐑芥倿閿旈敮鍋撶粭娑樻噽閻瑩鏌熸潏楣冩闁稿顑夐弻娑㈠焺閸愵亝鍠涢梺绋款儐閹瑰洤鐣疯ぐ鎺濇晝妞ゆ帒鍟犻崑鎾舵崉閵娿垹浜?min 闂?max+1 闂傚倸鍊搁崐鐑芥倿閿曞倹鍎戠憸鐗堝笒缁€澶屸偓鍏夊亾闁逞屽墴閸┾偓妞ゆ帊绀侀崵顒勬煕閵婏箑鈻曢柛鈹惧亾濡炪倖宸婚崑鎾绘煟韫囨柨鍝洪柟顔ㄥ洦鍋愰柤纰卞墯濞堥箖姊洪懖鈺婄劸闁诲繑姘ㄧ槐鐐哄炊椤掍胶鍘遍梺鍦亾椤ㄥ懘骞忕€ｎ€綁鎮滈懞銉㈡嫽婵炶揪缍€椤宕戦悩缁樼厱閹兼番鍊栭悵顏堟煙娓氬灝濡奸柣锝囧厴瀹曞爼濡搁妷顔荤穿?BlockPos 闂傚倸鍊搁崐椋庣矆娓氣偓楠炴牠顢曢妶鍌氫壕婵ê宕崢瀵糕偓瑙勬礀缂嶅﹪寮婚崱妤婂悑闁告侗鍠涚欢銏ゆ⒒娴ｇ懓顕滅紒璇插€胯棟妞ゆ牜鍋涢崙鐘层€掑锝呬壕闂佸搫澶囬崜婵嗩嚗閸曨厸鍋撻敐搴濇喚闁搞倕顑囩槐鎾诲磼濮樻瘷銏㈢磼缂佹﹫鑰跨€殿喖顭烽崹楣冨箛娴ｅ憡鍊梻浣告啞娓氭宕板璺何фい鎰╁€楃壕?
        return cached;
    }
}
