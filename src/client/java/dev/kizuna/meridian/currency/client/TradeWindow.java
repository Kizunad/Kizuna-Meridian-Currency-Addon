package dev.kizuna.meridian.currency.client;

import dev.kizuna.inventoryui.client.ClientRuntime;
import dev.kizuna.inventoryui.client.component.ItemDrawing;
import dev.kizuna.inventoryui.theme.ThemeTokens;
import dev.kizuna.inventoryui.window.UiWindowManager.Rect;
import dev.kizuna.meridian.currency.MerchantOffers.Page;
import dev.kizuna.meridian.currency.TradeWire;
import io.wispforest.owo.ui.base.BaseUIComponent;
import io.wispforest.owo.ui.core.OwoUIGraphics;
import io.wispforest.owo.ui.core.Sizing;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.ARGB;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static dev.kizuna.meridian.currency.TradeCounter.label;

final class TradeWindow extends BaseUIComponent {
    private static final int FILL = 100;
    private static final int PAD = 6;
    private static final int GAP = 3;
    private static final int LINE = 12;
    private static final int BUTTON = 16;
    private static final int TAB = 32;
    private static final int ICON = 20;
    private static final int ROW = 26;
    private static final int WALLET = 34;
    private static final int WIDE = 374;
    private static final int HALF = 2;
    private static final int NAME_LINES = 2;
    /** 招呼最多占两行；矮窗里占了第二行，货单、报价或钱袋栏就放不下时，只留一行。 */
    private static final int GREETING_LINES = 2;
    private static final String ELLIPSIS = "…";
    private static final int HAGGLE_FRACTION = 3;
    private static final int PRICE_COLUMN_FRACTION = 5;
    private static final int PAYMENT_LINE = LINE + PAD;
    /** 矮窗里要给掌柜的短话腾地方时，钱数几行收紧到这么高。 */
    private static final int TIGHT_PAYMENT_LINE = LINE + 1;
    private static final int QUANTITY_CELLS = 3;
    private static final int PRICE_COLOR = 0xFFF1CD98;
    private static final String TEXT = ThemeTokens.TEXT;
    private static final String MUTED = ThemeTokens.MUTED_TEXT;
    private static final String ACCENT = ThemeTokens.ACCENT;
    private static final Logger LOG = LoggerFactory.getLogger("meridian_currency");
    private static final FrameGuard GUARD = new FrameGuard(FabricLoader.getInstance().isDevelopmentEnvironment(),
            (entry, failure) -> LOG.warn("{}这一帧没画出来，同类错误只提示这一次", entry, failure));

    final TradeSession session;
    private final ClientRuntime runtime;
    private final Runnable leave;
    private final Font font = Minecraft.getInstance().font;
    private final List<Target> targets = new ArrayList<>();
    private OwoUIGraphics graphics;
    private int first;
    private int visible;
    private Rect listArea;
    private boolean details;
    // 验收读取本帧实际画出的提示行、商品标题、被裁掉的文字和钱袋栏上沿。
    final List<String> clipped = new ArrayList<>();
    List<String> noticeLines = List.of();
    List<String> headingLines = List.of();
    List<String> greetingLines = List.of();
    Rect noticeArea;
    int walletTop;

    record Target(String name, Rect rect, Runnable action) {}

    Target target(String name) {
        return targets.stream().filter(target -> name.equals(target.name())).findFirst().orElseThrow();
    }

    TradeWindow(TradeSession session, ClientRuntime runtime, Runnable leave) {
        this.session = session;
        this.leave = leave;
        this.runtime = runtime;
        sizing(Sizing.fill(FILL), Sizing.fill(FILL));
    }

    @Override
    public void draw(OwoUIGraphics context, int mouseX, int mouseY, float partialTicks, float delta) {
        if (!GUARD.draw("交易窗", () -> paint(context))) {
            // 画到一半的内容盖掉，也不留能点的按钮；标题栏归工作台画，窗口照样能拖能关。
            graphics = null;
            listArea = null;
            targets.clear();
            context.nextStratum();
            context.fill(x, y, x + width, y + height, ARGB.opaque(runtime.color(ThemeTokens.PANEL)));
        }
    }

    private void paint(OwoUIGraphics context) {
        graphics = context;
        // 货单遮住世界中的姓名牌，窗框仍使用工作区主题。
        context.fill(x, y, x + width, y + height, ARGB.opaque(runtime.color(ThemeTokens.PANEL)));
        targets.clear();
        clipped.clear();
        noticeLines = List.of();
        headingLines = List.of();
        greetingLines = List.of();
        noticeArea = null;
        listArea = null;
        int right = x + width - PAD;
        int left = x + PAD;
        if (right <= left) {
            graphics = null;
            return;
        }
        int top = y + PAD;
        int bottom = y + height - PAD - WALLET;
        int body = header(left, right, top);
        if (width < WIDE) {
            if (details) {
                detail(left, right, body);
            } else {
                list(left, right, body, bottom);
            }
        } else {
            int middle = x + width / HALF;
            list(left, middle - PAD, body, bottom);
            // 窗太矮时正文区没有高度，分隔线不画。
            if (bottom > body) {
                fill(new Rect(middle, body, 1, bottom - body), ThemeTokens.BORDER);
            }
            detail(middle + PAD, right, body);
        }
        walletTop = bottom + GAP;
        wallet(left, right, walletTop);
        graphics = null;
    }

    private int header(int left, int right, int top) {
        int tabs = right - TAB * HALF - GAP;
        var name = session.merchant.copy().withStyle(net.minecraft.ChatFormatting.BOLD);
        var clipped = font.substrByWidth(name, tabs - left - GAP);
        graphics.text(font, net.minecraft.locale.Language.getInstance().getVisualOrder(clipped),
                left, top + GAP, runtime.color(TEXT), false /* shadow */);
        int greetingX = left + font.width(name) + PAD;
        int firstLine = top + BUTTON + GAP;
        int ruleY;
        String greeting = session.words.getString();
        // 换成说货的话时按两句里长的那句留地方，底下的货单不跟着跳。
        int widest = Math.max(font.width(greeting), font.width(session.greeting));
        if (width < WIDE || tabs - PAD - greetingX < widest) {
            var lines = wrap(session.words, right - left);
            int held = Math.clamp(Math.max(lines.size(), wrap(session.greeting, right - left).size()), 1, GREETING_LINES);
            if (held > 1 && !roomy(left, right, services(left, right, firstLine + held * LINE, false /* draw */) + GAP)) {
                held = 1;
            }
            greeting(lines, held, left, right, firstLine);
            ruleY = firstLine + held * LINE;
        } else {
            text(greeting, greetingX, top + GAP, tabs - PAD - greetingX, MUTED);
            ruleY = firstLine;
        }
        tab(Page.BUY, tabs, top);
        tab(Page.SELL, right - TAB, top);
        ruleY = services(left, right, ruleY, true /* draw */);
        rule(left, right, ruleY);
        return ruleY + GAP;
    }

    /** 招呼写成 {@code held} 行；写不完的，末行收在省略号上。 */
    private void greeting(List<FormattedText> lines, int held, int left, int right, int top) {
        var shown = new ArrayList<>(lines.stream().map(FormattedText::getString).limit(held).toList());
        if (lines.size() > held) {
            String last = shown.removeLast();
            shown.add(font.plainSubstrByWidth(last, Math.max(0, right - left - font.width(ELLIPSIS))) + ELLIPSIS);
            clipped.add(session.words.getString() + " -> " + String.join("", shown));
        }
        for (int i = 0; i < shown.size(); i++) {
            line(FormattedText.of(shown.get(i)), left, top + i * LINE, MUTED);
        }
        greetingLines = List.copyOf(shown);
    }

    /** 正文从 {@code body} 起，货单还摆得下两行、报价和按钮也不压钱袋栏。 */
    private boolean roomy(int left, int right, int body) {
        int bottom = y + height - PAD - WALLET;
        boolean split = width >= WIDE;
        if ((split || !details) && bottom - body < LINE + ROW * HALF) {
            return false;
        }
        var rows = session.rows();
        if (!split && !details || rows.isEmpty()) {
            return true;
        }
        int from = split ? x + width / HALF + PAD : left;
        int heading = wrap(rows.get(session.row).goods().getHoverName(), right - nameX(from)).size();
        int debitY = body + Math.max(1, heading) * LINE + GAP + BUTTON + GAP + TIGHT_PAYMENT_LINE;
        int notice = wrap(session.notice, right - from).size() * LINE;
        int below = session.bill != null ? TIGHT_PAYMENT_LINE + LINE + notice : Math.max(TIGHT_PAYMENT_LINE + LINE, notice);
        return debitY + below + GAP + BUTTON <= bottom;
    }

    /** 右栏标题行里，货名从哪儿起。 */
    private int nameX(int left) {
        return width < WIDE ? left + TAB + GAP
                : left + font.width(label(session.page == Page.BUY ? "order_buy" : "order_sell").getString()) + PAD;
    }

    /** 钱货两页办不了的事，一排按钮；一行摆不下就换行。返回下沿；{@code draw} 为假只量不画。 */
    private int services(int left, int right, int top, boolean draw) {
        if (session.buttons.isEmpty()) {
            return top;
        }
        int buttonX = left;
        int rowY = top;
        for (var button : session.buttons) {
            String name = button.label().getString();
            int wide = Math.min(right - left, font.width(name) + PAD * HALF);
            if (buttonX > left && buttonX + wide > right) {
                buttonX = left;
                rowY += BUTTON + GAP;
            }
            if (draw) {
                button(new Rect(buttonX, rowY, wide, BUTTON), button.id().toString(), name, TEXT, () -> {
                    session.serve(button);
                    leave.run();
                });
            }
            buttonX += wide + GAP;
        }
        return rowY + BUTTON + GAP;
    }

    private void tab(Page page, int left, int top) {
        var box = new Rect(left, top, TAB, BUTTON);
        var title = page == Page.BUY ? "buy" : "sell";
        button(box, title, session.page == page ? ACCENT : TEXT, () -> {
            first = 0;
            details = false;
            session.turn(page);
        });
    }

    private void list(int left, int right, int top, int bottom) {
        int priceWidth = Math.max(TAB, (right - left) / PRICE_COLUMN_FRACTION);
        var rows = session.rows();
        // 价格不能裁：少一截就成了别的数，列宽跟着最长的价钱走。
        for (var row : rows) {
            priceWidth = Math.max(priceWidth, font.width(row.price()) + GAP);
        }
        int stockWidth = TAB;
        int priceX = right - priceWidth;
        int stockX = priceX - stockWidth;
        text(label("list").getString(), left, top, stockX - left, TEXT);
        // 卖货页这个数是店家还收的和客人身上有的里小的那个。
        String stock = session.page == Page.BUY ? "remaining" : "remaining_sell";
        text(label(stock).getString(), stockX, top, stockWidth, MUTED);
        right(label("price").getString(), priceX, right, top, MUTED);
        int start = top + LINE;
        listArea = new Rect(left, start, right - left, Math.max(1, bottom - start));
        visible = Math.max(1, listArea.height() / ROW);
        first = Math.clamp(first, 0, Math.max(0, rows.size() - visible));
        for (int i = first; i < rows.size() && i < first + visible; i++) {
            int lineY = start + (i - first) * ROW;
            var bounds = new Rect(left, lineY, right - left, ROW - 1);
            var row = rows.get(i);
            drawRow(row, bounds, stockX, priceX, i);
        }
        if (rows.isEmpty()) {
            String none = session.page == Page.BUY ? "empty" : "empty_sell";
            text(label(none).getString(), left, start + PAD, right - left, MUTED);
        }
        if (rows.size() > visible) {
            int track = listArea.height();
            int thumb = Math.max(GAP, track * visible / rows.size());
            int offset = (track - thumb) * first / (rows.size() - visible);
            fill(new Rect(right - 1, start + offset, 1, thumb), ACCENT);
        }
    }

    private void drawRow(TradeWire.Row row, Rect box, int stockX, int priceX, int index) {
        int left = box.x();
        int top = box.y();
        int right = left + box.width();
        if (index == session.row) {
            fill(box, ThemeTokens.CONTROL_HOVER);
            fill(new Rect(left, top, 1, box.height()), ACCENT);
        }
        var goods = row.goods();
        ItemDrawing.drawStack(graphics, goods, left + GAP, top + GAP, ICON, ICON);
        int nameX = left + GAP + ICON;
        var lines = font.split(goods.getHoverName(), Math.max(1, stockX - GAP - nameX));
        int count = Math.min(NAME_LINES, lines.size());
        int nameY = top + (ROW - count * font.lineHeight) / HALF;
        for (int i = 0; i < count; i++) {
            graphics.text(font, lines.get(i), nameX, nameY + i * font.lineHeight, runtime.color(TEXT),
                    false /* shadow */);
        }
        int center = top + (ROW - font.lineHeight) / HALF;
        text(availableText(row), stockX, center, priceX - stockX, MUTED);
        amount(row.price(), priceX, right - GAP, center);
        rule(left, right, top + box.height());
        targets.add(new Target(row.id().toString(), box, () -> {
            details = true;
            session.select(index);
        }));
    }

    static String availableText(TradeWire.Row row) {
        var goods = row.goods();
        int lots = row.available();
        // 按份交易时，余量与数量键都以整份计。
        if (goods.getCount() > 1) {
            return label("stock.lots", lots).getString();
        }
        var itemId = BuiltInRegistries.ITEM.getKey(goods.getItem());
        String itemFormat = "trade." + itemId.toLanguageKey() + ".count";
        String fallback = Language.getInstance().getOrDefault(row.countFormat(), "%s");
        return Component.translatableWithFallback(itemFormat, fallback, lots).getString();
    }

    private void detail(int left, int right, int top) {
        int nameX = nameX(left);
        if (width < WIDE) {
            button(new Rect(left, top, TAB, LINE), "back", ACCENT, () -> details = false);
        } else {
            text(label(session.page == Page.BUY ? "order_buy" : "order_sell").getString(), left, top, right - left, TEXT);
        }
        var rows = session.rows();
        if (!rows.isEmpty()) {
            var selected = rows.get(session.row);
            var heading = wrap(selected.goods().getHoverName(), right - nameX);
            for (int i = 0; i < heading.size(); i++) {
                var line = heading.get(i);
                line(line, right - font.width(line), top + i * LINE, MUTED);
            }
            headingLines = heading.stream().map(FormattedText::getString).toList();
            int content = top + Math.max(1, heading.size()) * LINE + GAP;
            quantity(left, right, content, selected);
            quote(left, right, content);
        }
    }

    private void quote(int left, int right, int content) {
        var bill = session.bill;
        int totalY = content + BUTTON + GAP;
        int debitY = totalY + PAYMENT_LINE;
        text(label("total").getString(), left, totalY, TAB, MUTED);
        int below = PAYMENT_LINE + LINE;
        if (bill != null) {
            var total = bill.total().copy().withStyle(ChatFormatting.BOLD).withColor(PRICE_COLOR);
            amount(total, left + TAB, right, totalY);
            // 报得出价时掌柜另有一句短话，写在钱数底下，按钮让出那几行；矮窗里先收紧钱数几行，还让不出就不写，不压钱袋栏。
            int needed = wrap(session.notice, right - left).size() * LINE;
            int room = y + height - PAD - WALLET - (debitY + below + GAP + BUTTON);
            int saved = PAYMENT_LINE - TIGHT_PAYMENT_LINE;
            int step = PAYMENT_LINE;
            if (needed > room && needed <= room + saved * 2) {
                step = TIGHT_PAYMENT_LINE;
                debitY -= saved;
                below -= saved;
                room += saved * 2;
            }
            int paymentY = debitY;
            for (var payment : session.payments()) {
                payment(left, right, paymentY, payment.label(), payment.coins());
                paymentY += step;
            }
            if (needed <= room) {
                below += notice(left, right, debitY + below, MUTED);
            }
        } else {
            // 提示超过原有两行空位时，按钮按实际行数下移；和报得出价时一样，放不下先收紧。
            int needed = Math.max(below, wrap(session.notice, right - left).size() * LINE);
            if (debitY + needed + GAP + BUTTON > y + height - PAD - WALLET) {
                debitY -= PAYMENT_LINE - TIGHT_PAYMENT_LINE;
                below -= PAYMENT_LINE - TIGHT_PAYMENT_LINE;
            }
            below = Math.max(below, notice(left, right, debitY, ACCENT));
        }
        int confirmY = debitY + below + GAP;
        var confirm = new Rect(left, confirmY, right - left, BUTTON);
        if (session.notice.equals(label("stale")) || session.notice.equals(label("done"))) {
            button(confirm, "requote", ACCENT, session::request);
            return;
        }
        if (session.haggles()) {
            // 讲价占成交按钮右边三分之一，窄窗也不多占一行。
            int wide = (confirm.width() - GAP) / HAGGLE_FRACTION;
            button(new Rect(right - wide, confirmY, wide, BUTTON), "haggle", TEXT, session::haggle);
            confirm = new Rect(left, confirmY, confirm.width() - wide - GAP, BUTTON);
        }
        String action = session.page == Page.BUY ? "purchase" : "sale";
        Runnable accept = session::confirm;
        button(confirm, action, bill == null ? MUTED : ACCENT, bill == null ? null : accept);
    }

    /** 从这一行起写提示，返回占了多高；报价回来前提示为空，没有提示区域。 */
    private int notice(int left, int right, int top, String color) {
        var notice = wrap(session.notice, right - left);
        for (int i = 0; i < notice.size(); i++) {
            line(notice.get(i), left, top + i * LINE, color);
        }
        noticeLines = notice.stream().map(FormattedText::getString).toList();
        if (!notice.isEmpty()) {
            noticeArea = new Rect(left, top, right - left, notice.size() * LINE);
        }
        return notice.size() * LINE;
    }

    private void quantity(int left, int right, int top, TradeWire.Row row) {
        var goods = row.goods();
        int limit = Math.min(row.available(), goods.getMaxStackSize() / goods.getCount());
        int minus = right - BUTTON * QUANTITY_CELLS;
        text(label("quantity").getString(), left, top + GAP, minus - left, MUTED);
        button(new Rect(minus, top, BUTTON, BUTTON), "minus", session.lots > 1 ? TEXT : MUTED,
                () -> session.adjust(-1));
        right(Integer.toString(session.lots), minus + BUTTON, right - BUTTON - GAP, top + GAP, TEXT);
        button(new Rect(right - BUTTON, top, BUTTON, BUTTON), "plus", session.lots < limit ? TEXT : MUTED,
                () -> session.adjust(1));
    }

    private void payment(int left, int right, int top, String kind, List<TradeWire.Coin> coins) {
        var label = label(kind).getString();
        text(label, left, top, right - left, MUTED);
        int start = left + font.width(label) + GAP;
        if (coins.isEmpty()) {
            right(label("no_change").getString(), start, right, top, TEXT);
            return;
        }
        int end = right;
        for (var coin : coins.reversed()) {
            var stack = stack(coin);
            String name = stack.getHoverName().getString() + " × " + coin.count();
            if (coins.size() > 1) {
                name = "×" + coin.count();
            }
            int iconX = end - Math.min(font.width(name), Math.max(1, end - start - BUTTON)) - BUTTON;
            ItemDrawing.drawStack(graphics, stack, iconX, top - GAP, BUTTON, BUTTON);
            right(name, iconX + BUTTON, end, top, TEXT);
            end = iconX - GAP;
        }
    }

    private void wallet(int left, int right, int top) {
        rule(left, right, top);
        var stock = session.stock;
        var coins = stock.wallet();
        int start;
        int coinY;
        if (width < WIDE) {
            text(label("wallet").getString(), left, top + GAP, TAB, MUTED);
            right(stock.balance().getString(), left + TAB, right, top + GAP, TEXT);
            start = left;
            coinY = top + PAD + LINE;
        } else {
            coinY = top + PAD;
            text(label("wallet").getString(), left, coinY, right - left, MUTED);
            text(stock.balance().getString(), left, coinY + LINE, right - left, TEXT);
            start = left + Math.max(TAB * HALF, font.width(stock.balance()) + PAD);
        }
        int cell = (right - start) / Math.max(1, coins.size());
        for (int i = 0; i < coins.size(); i++) {
            var coin = coins.get(i);
            var stack = stack(coin);
            int cellX = start + i * cell;
            ItemDrawing.drawStack(graphics, stack, cellX, coinY, ICON, ICON);
            int nameX = cellX + ICON;
            text(stack.getHoverName().getString(), nameX, coinY, cell - ICON, MUTED);
            String unitKey = "trade." + coin.item().toLanguageKey() + ".count";
            var count = Component.translatableWithFallback(unitKey, "× %s", coin.count());
            text(count.getString(), nameX, coinY + font.lineHeight, cell - ICON, TEXT);
        }
    }

    private static ItemStack stack(TradeWire.Coin coin) {
        return new ItemStack(BuiltInRegistries.ITEM.getOptional(coin.item()).orElseThrow());
    }

    private void rule(int left, int right, int top) {
        fill(new Rect(left, top, right - left, 1), ThemeTokens.BORDER);
    }

    private void fill(Rect box, String token) {
        graphics.fill(box.x(), box.y(), box.x() + box.width(), box.y() + box.height(), runtime.color(token));
    }

    private void button(Rect box, String key, String color, Runnable action) {
        button(box, key, label(key).getString(), color, action);
    }

    private void button(Rect box, String key, String name, String color, Runnable action) {
        var token = color.equals(ACCENT) ? ThemeTokens.CONTROL_HOVER : ThemeTokens.CONTROL;
        fill(box, token);
        int left = box.x() + Math.max(0, box.width() - font.width(name)) / HALF;
        text(name, left, box.y() + (box.height() - font.lineHeight) / HALF, box.width(), color);
        targets.add(new Target(key, box, action));
    }

    private void amount(Component amount, int left, int end, int top) {
        var shown = font.substrByWidth(amount, Math.max(1, end - left));
        if (!shown.getString().equals(amount.getString())) {
            clipped.add("price " + amount.getString() + " -> " + shown.getString());
        }
        var value = Language.getInstance().getVisualOrder(shown);
        int color = runtime.color(TEXT);
        if (runtime.uiVersion() == dev.kizuna.inventoryui.workspace.UiVersion.MODERN) {
            color = PRICE_COLOR;
        }
        graphics.text(font, value, end - font.width(value), top, color, false /* shadow */);
    }

    private void right(String name, int left, int end, int top, String color) {
        int available = end - left;
        text(name, end - Math.min(font.width(name), available), top, available, color);
    }

    /** 原版换行只认空格，中文整句会让句号单独掉到下一行；这里按中文断行规则分段，标点跟着前一个字走。 */
    private List<FormattedText> wrap(Component value, int available) {
        String text = value.getString();
        var breaks = BreakIterator.getLineInstance(Locale.SIMPLIFIED_CHINESE);
        breaks.setText(text);
        var lines = new ArrayList<FormattedText>();
        var line = new StringBuilder();
        int start = 0;
        for (int end = breaks.next(); end != BreakIterator.DONE; end = breaks.next()) {
            String piece = text.substring(start, end);
            start = end;
            if (font.width((line + piece).strip()) <= available) {
                line.append(piece);
                continue;
            }
            push(lines, line);
            // 单段比整行还宽时按字切。
            piece.codePoints().forEach(codePoint -> {
                if (font.width((line + Character.toString(codePoint)).strip()) > available) {
                    push(lines, line);
                }
                line.appendCodePoint(codePoint);
            });
        }
        push(lines, line);
        return lines;
    }

    private static void push(List<FormattedText> lines, StringBuilder line) {
        String done = line.toString().strip();
        if (!done.isEmpty()) {
            lines.add(FormattedText.of(done));
        }
        line.setLength(0);
    }

    private void line(FormattedText value, int left, int top, String color) {
        var order = Language.getInstance().getVisualOrder(value);
        graphics.text(font, order, left, top, runtime.color(color), false /* shadow */);
    }

    private void text(String name, int left, int top, int available, String color) {
        var shown = available > 0 ? font.plainSubstrByWidth(name, available) : "";
        if (!shown.equals(name)) {
            clipped.add(name + " -> " + shown);
        }
        if (available > 0) {
            graphics.text(font, shown, left, top, runtime.color(color), false /* shadow */);
        }
    }

    @Override
    public boolean onMouseDown(MouseButtonEvent click, boolean doubled) {
        if (click.button() == 0) {
            for (var target : targets) {
                if (target.rect().contains(x + click.x(), y + click.y())) {
                    if (target.action() == null) {
                        return false;
                    }
                    target.action().run();
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean onMouseScroll(double mouseX, double mouseY, double amount) {
        if (listArea == null || !listArea.contains(x + mouseX, y + mouseY)) {
            return false;
        }
        int limit = Math.max(0, session.rows().size() - visible);
        first = Math.clamp(first - (int) Math.signum(amount), 0, limit);
        return true;
    }
}
