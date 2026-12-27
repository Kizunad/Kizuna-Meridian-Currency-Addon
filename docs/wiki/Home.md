# 铜钱银两

创造栏的「铜钱银两」页收录全部面额。暂停菜单（Esc）里的「铜钱银两图鉴」按钮列出名称与说明（图鉴不登记在原版快捷操作键上：那一键默认 G，和守式同键），背包中的实物可手持、丢出或放进容器。

| 物品 | 面额 | 每栈上限 |
| --- | --- | --- |
| 铜钱 | 一文 | 64 |
| 一贯钱 | 一千文 | 16 |
| 碎银 | 一钱银，折一百文 | 64 |
| 银锭 | 一两银，折一千文 | 16 |

## 调用服务

在服务端主线程经 `CurrencyService.get(server)` 取得本世界服务。`player(player)` 使用本人原版随身物品槽（含快捷栏），加上正挂在腰上的钱袋、荷包。哪些袋子算钱袋由物品标签 `meridian_currency:coin_purses` 定。付账时两边合起来算：先花随身物品槽里的，花完再动钱袋，同一处先拿张数最少的那堆；要找零时按找回最少的付法来；收进来的钱和找零先进钱袋，放不下再进随身物品槽；钱袋只收钱，货物不进去。塞在别的背包里、拿在手里、放在地上和箱子里的袋子都不算。生物商人用 `merchant(mob)` 从背囊收付。独立钱匣首次调用 `openTill(id, slots)` 时由内容宿主提供库存，空栈也占一格，以后用 `openTill(id)` 重开。

1. 内容宿主核对事件权限、距离、收付方向及可售商品。用 `operationId(actor, event, branch, delivery)` 生成稳定操作号，重进同一步时先查 `receipt(id)`。
2. `quote(payer, payee, price, goods)` 给出本次扣款和找零各面额的件数。货物来自收款方，组件随实物转交；纯收付用三参数重载。剧情价格例为 `{"currency_id":"meridian_currency:copper","units":120}`，可用 `Price.CODEC` 读取。银的最小单位为钱。`catalog.format(price)` 按客户端语言显示文、钱或两。
3. 货郎通过 `exchange(customer, till, input, output, lots)` 指定两种面额。调用方和钱匣必须实际持有所交实物及空间。该方法和付款返回同一种报价。
4. `settle(id, quote)` 再核双方版本及格内物品，返回含操作号、双方、价单和实付实找的回执。只有已确认的回执才能推进剧情。收到 `TradeRejected` 时让玩家重选或重新报价。同一操作号绑定同一业务意图。

世界的 `meridian_currency/` 保存交易流水，每个账户只留最近一笔的库存；更早的在存世界时删掉库存、挪进 `receipts/` 只留回执，开服不读，查到才读；`tills/` 保存钱匣首次库存。服务先刷盘再应用各方的变更槽；玩家的已应用序号与库存同档保存。玩家一侧的流水记原版全部格和成交后的整份随身存档（背包仓 `WornPouches.image` 给出，压缩保存），玩家档比流水旧时整份补上，钱袋里外挪过的钱不多不少；旧流水没有随身存档，照旧只补格子。重登按序补齐，钱匣按初存与流水还原。备份和还原应以整个世界为单位。

## 商人货单和会话

内容包在 `data/<namespace>/merchant_offers/<name>.json` 定义货单，宿主以
`<namespace>:<name>` 引用。根对象的 `offers` 是有序数组，两页分别保留本方向的行序。
每行的 `id` 在同一货单内唯一，`direction` 从玩家角度取 `buy` 或 `sell`。
`goods` 使用原版物品栈（含组件，`count` 是每份件数），`price` 是每份的价格。
单件货的余量优先使用物品翻译键 `trade.<命名空间>.<物品路径>.count`。货行可以在 `count_format` 指定备用翻译键，
如 `trade.meridian_currency.stock.scrolls`，中文为「%s 卷」，英文为「%s」。省略时中文用「个」；多件一份按「份」计。
收购行另填正整数 `target`，按钱匣里同物品、同组件的实物数扣减可收数量。
一份货单写坏只影响那一份：日志记一行错误，`/reload` 时沿用重载前的那份，开服时当作没有这份，用它的摊位不开窗，客人看到一句今天没货；别的货单照常。开发环境里开服读到写坏的会直接停下。已有钱匣继续使用存档。[示例数据包](../../src/gametest/resources/data/meridian_currency_gametest/merchant_offers/counter.json)

1. 在服务端主线程取 `CurrencyService.get(server).merchants()`。宿主以持久摊位 ID、货单 ID、
   当前演员和即时授权条件构造 `Stall`；货天天换、价钱看人的见「怎么把一个卖东西的 NPC 接到交易界面」。用 `open(player, stall)` 建立会话。演员的真实背囊同时容纳钱货，收货与找零使用其中的空格。
   生物商人的背囊放不下收进的散钱时，按目录的等值拆兑并成钱串、银两再入袋，总文数不变，带刻字等组件的钱不并；并了仍放不下才以 `SPACE` 拒绝。`quote` 的拒绝带 `full()`，说明是付款方还是收款方放不下，回绝话据此说对人。
2. `view` 给出两页货行、按件成份的数量、货单版本、钱匣水位、各实物面额及按结算组折算的总值。
   `availableLots` 反映现货与收购限额，能否付钱、放下货和找零由选货报价决定。
3. `select` 只接受会话、所见货单版本、页、从零开始的行号、份数及递增请求序号。
   服务端返回合价和付款方视角的实付、实找。一个会话只保留最新选货。
4. 用 `confirm(player, ticket)` 确认；重传沿用同一个凭据。已成交返回原回执。未成交时复核
   玩家、演员、距离、宿主授权、货单与双方实物版本，过期须再次选货。其他观察者可用
   `view` 刷新余量并比较钱匣水位。关窗调用 `close(player, sessionId)`。
5. 报价只留在内存；`confirm` 结算前，世界目录 `meridian_currency/merchant-tickets/` 为每位玩家原子保存这张凭据。
   会话中 `lastTicket(player)` 给出当前报价的凭据，重连后给出最近提交确认的凭据；已成交可取原回执，只报价的订单须重新选货。
   交易窗口的选货包按玩家限频：每个刷新周期（10 tick）即时报价 6 包，超出的只保留最后一包，到下个周期再报价。

宿主在玩家与商人交互时调用 `TradeCounter.open(player, stall, greeting)`。此入口在服务端开匣并将当前货单发给玩家。窗口使用玩家选择的工作台外框，关闭、离开工作台或商人离场均释放会话。钱货明细来自服务端报价，货单或钱包变动后须重新看价，再确认成交。[窗口入口](../../src/main/java/dev/kizuna/meridian/currency/TradeCounter.java)

## 怎么把一个卖东西的 NPC 接到交易界面

货固定、价钱人人一样的，写一份 `merchant_offers` 货单，用四个参数的 `Stall`（货郎、农夫就是这样）。货天天换、价钱看人的，用现开的货单，不必写货单文件：

1. 他的货和钱都放进他自己的背囊（`MobInventories`），背囊里没有的卖不出去。
2. 写一个「此刻给这位客人看什么」的函数，返回 `MerchantOffers.Line` 列表：`BUY` 是客人能买的，`SELL` 是客人身上他肯收的；`goods` 的件数是一份几件，`price` 是给这位客人的实价，`lots` 是最多做几份。行号 `id` 要稳：同一样东西每次都给同一个号，不然客人选中的那一行会跳掉。
3. `Stall.live(摊位 UUID, 演员, new Stall.Live(距离, 函数), 还做不做)`，再调 `TradeCounter.open(player, stall, 招呼)`。招呼那句显示在窗口上方。
4. 函数每半秒、每次报价和成交前都会重问，别在里头做重活、别改东西。价或货变了，客人手上的报价自动作废，窗里提示重新报价。
5. 「还做不做」返回假，窗口就关。客人走出距离、演员死了也关。它每刻都会被问，只看现成的状态。
6. 钱货两页办不了的事（定打、当东西、搭话）用 `Stall.Service` 摆成按钮：`stall.with(new Stall.Counter(按钮, 找不开时的话))`，两种货单都能用。客人点了，窗口先关，再在服务端跑宿主给的动作，后面的话在聊天框里说。
7. `TradeCounter.trading(player, actor)` 问这位客人是不是还开着他的窗，`TradeCounter.dismiss(player, actor)` 主动收摊。

照着抄：商人仓的 `ShopDesk`（现开货单、带按钮），社交仓的 `Shops`（固定货单）。撤掉聊天框里原来的看货、问价、买下，别两套并存。钱不够、放不下、找不开的提示窗口自己会说；找不开想用店家自己的话，写在 `Stall.Counter` 的第二项。客人点到一样能买的货时想让他说一句，写在第三项：给货、回一句话，显示在窗口上方招呼那一行；同一样货每次要回同一句。让客人能讲价，第四项给一个 `Stall.Haggle`：`open` 说这样货还能不能讲，`ask` 办一次并答一句话；讲下来的价、当天不卖，由宿主写进现开货单，窗口会自己重新报价。收客人的东西时想解释价钱，接着写 `.buying(…)` 给一个 `Stall.Buying`：`note` 是报价底下的一句短话（比如「磨旧了」），`noFunds` 是钱匣付不起这一件时的说法；`declines` 是这样东西为什么不收（货单里照样写这一行，份数写 0），单价那栏会改写「不收」；给空的就照旧。想在收下东西以后做点什么（记账、改态度），覆写 `bought`：钱货两清后叫一次，给的是这一笔的全部件数。

## 生物随身钱财

[钱数表](../../src/main/resources/data/meridian_currency/mob_purses.json)可由同路径数据包覆盖。
每行 `types` 列出实体 ID，`mortal`、`wandering_qi`、`true_qi` 下的键是面额物品，值是件数闭区间。
各面额独立抽数。无身体或游炁未开脉按凡人档，真炁及以上取最高档。巡逻队长和带
`meridian_currency.purse_leader` 实体标签的头目再抽一份 `leader_bonus`。猪灵蛮兵有独立档位。
新增面额时，同时登记货币目录与拾取物品标签 `meridian_mob_inventory:pocket_money`。

出生配装完成后，生物首次 tick、开包查看、开担交易或结算掉落时，按当时已有的身体快照发一次钱。旧实体按同样规则补领。
没有身体时按凡人档，后来建身或晋境不补差额。
僵尸、骷髅两类（连同僵尸猪灵、凋灵骷髅）没修为的不带钱，有修为的照发。满囊的溢出实物落在脚边。取走、交易或死亡都改变背囊里的实物。
演员的成交水位和背囊随实体一起存档，旧货郎首次开包时从旧账取回成交后所余的钱货。

## 扩充目录

模组元数据的 `custom.meridian_currency:catalog` 指向一个随模组分发的 JSON 文件。启动时先合并所有币种，再登记面额，最后核对两向拆兑。模板见[正式目录](../../src/main/resources/data/meridian_currency/currency.json)。

- `currencies` 声明 ID、结算组和每一最小单位的组内整数价值。新币可使用独立结算组。可选的 `units_per_major` 设置大单位的最小单位数。
- `denominations` 声明物品 ID、币种、面额和堆叠数，顺序也是创造页顺序。为物品配齐模型、贴图、语言键及图鉴条目。
- 面额里的 `splits_into` 写明付账时能当场解开成哪种散钱（一贯钱解成铜钱），要有对应的 `exchanges`。玩家付账、钱匣找不开时才解：数出该收的，剩下的还给玩家；钱匣里有碎银就先等价换掉整百文，有几块换几块，钱匣总文数不变。玩家放不下就以 `SPACE` 拒绝。刻字、改名的不解。碎银、银锭没有这一项，找不开仍以 `CHANGE` 拒绝。
- `exchanges` 明列允许兑换的两端件数。两种物品须同属一组且总值相同。一条规则同时允许反向拆兑。

## 实物交换与封包

固定实物对价使用 `barter(from, to, tender, goods)` 报价，再用业务操作号 `settle`。票面、签号、附魔等组件参与匹配。

剧情宿主在开柜时用 `CurrencyService.parcels().arrive(mob, visit)` 领取原商人 UUID 的库存，撤场时先 `depart(mob, visit)`，成功后才移除实体。重绑同一次访客沿用 visit，新一次到访换 visit。退场登记覆盖整个真实背囊，包括当夜买进的实物。

1. 用 `Seal(wrapper, payment, contents, dawn)` 和 `Offer(order, goods, seal)` 固定订单。payment 来自目录中的实际面额与件数，dawn 取首次挂牌时的 `ParcelEscrow.nextDawn(overworldClockTime)`。签底只在服务端保存。邀请前 `preview`；玩家确认后按同一行与夜次复核并调用 `sell`。
2. 流水一次保存双方槽位、带组件的原银与封包，兑现前原银只属于该订单。封包序号从 0 开始；挂失按下一序号 `reissue`，新包落账时旧包失效。记录的首笔订单号可作为 `CurrencyService.receipt` 的索引。
3. 次晨起在持有人所在处调用 `open(player, order, serial)`。真包交付封存的原银，假包交纸并退回摊主或其退场库存。重绑商人时调用 `arrive` 可取回暂存退款。背包放不下时整笔仍可重试；重复兑付原序号可重查原回执。[服务端接口](../../src/main/java/dev/kizuna/meridian/currency/ParcelEscrow.java)

## 案级实物托管

剧情案子要暂扣、预置或归还整栈实物时，用 `CurrencyService.items()` 拿到 `ItemEscrow`。托管匣按调用方给的案级 UUID 开，共九格。存入和领取都要传调用方派生的稳定操作号，重试时返回原回执。

1. `deposit(operation, from, escrow, goods)`：把几栈带完整组件的原物从付出方移进托管匣。件数或组件有一栈对不上，整笔拒收（`GOODS`）。
2. `claim(operation, escrow, to)`：整匣交给领取方。放不下时拒收（`SPACE`），托管匣原样保留，之后可以用同一操作号再领。匣是空的、又没有回执时拒收（`GOODS`）。
3. `stock(escrow, goods)`：预置奖货。只在这只匣第一次打开时放进去，之后再调用只读原库存，不会重复造货。不要用它预置钱币。
4. `contents(escrow)`：查看匣中实物的副本。回执用 `CurrencyService.receipt(operation)` 查。[服务端接口](../../src/main/java/dev/kizuna/meridian/currency/ItemEscrow.java)
