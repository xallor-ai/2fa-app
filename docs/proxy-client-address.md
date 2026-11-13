# 反代客户端身份与限流修复

2026-11-13—14。本轮在部署缺口审计中确认：原ServerMain无论TLS代理声明都使用TCP对端作为IP桶，普通反代后全部用户共享120/min预算。新增真实安装生产JVM的失败回归，两个实际source-bound TCP客户端127.0.0.2/.3经JDK本地反代访问health，旧实现预期200实际429；不是手工调用service或模拟IP函数。原始red日志/XML保留。

## 设计

新增独立ClientAddressPolicy与XALLOR_CLIENT_IP_PROXIES精确字面量名单，非空要求显式TLS代理声明。默认/非名单对端忽略转发头；名单对端只消费一个X-Real-IP，缺头回退peer，非法/多值400。IPv4/IPv6与mapped规范化；不解析DNS、CIDR、zone、方括号端口或多跳链，也不使用XFF/Forwarded。所有HTTP准入和业务IP预算调用同一个策略，配置由实际ServerMain传入。部署方式见server-account.md。

真实本地代理覆盖用户伪造头，用实际socket来源构造上游X-Real-IP；70+70初始请求分别成功，A再50次后第121次429，B仍能继续。生产JVM/SQLite持久限流与原配置兼容性一起验证。纯策略单测不是实际反代证明；实际JDK反代也不是NGINX/TLS部署证明。

## 验证范围

原失败构建1分16秒；首轮新策略5个UT与1个真实proxy用例通过，1分33秒。后续补默认/非名单旋转伪造头仍受socket预算、可信非法/重复头真实HTTP拒绝，完整server重跑记录在evidence/proxy-admission-2026-11-13。所有网络均为loopback公开fixture，无用户公网SMTP、域名或代理。

精确名单是网络信任边界，不能替代后端防火墙或代理覆盖头配置。同机进程若能连接受信任loopback可自报客户端身份；全局限流继续限制总量。非法可信头在业务准入前被拒绝，不证明边缘DoS保护；连接/头大小/速率需真实代理另配。IPv6规范化使用JDK数字字面量解析，没有hostname输入；公网IPv6/多代理拓扑仍待验。

整体T06/T07、完整安全复核、公网TLS与邮件投递、Android/R8、高OS/真机及既有host GPU P2继续未关闭。生产后端本轮有改动，新包应单独交付，不覆盖历史ZIP或继承旧包完整验收。


## 回归揭示的邮件初始化阻塞

首轮完整51项50通过/1旧SMTP容量测试失败，9分32秒。原判据未放宽；定向同源码仍失败。新增仅失败时的计数/HTTP状态与自有进程线程栈，3秒时accepted0/held0，两条HTTP pending。原栈明确在InternetAddress.getLocalHostName→UniqueValue.getUniqueMessageIDValue→MimeMessage.saveChanges→SmtpMailSender，不在新的IP解析逻辑。

先显式设置mail.from为已验证发件地址后，连接数变为2但DATA仍未到；第二份栈定位SMTPTransport.getLocalHost→InetAddress.getCanonicalHostName。再设置mail.smtp.localhost为同一已验证发件域后，原严格单项通过（1分13秒），两条DATA held88ms、第三拒绝/无第三连接、释放后两邮件验证码验证和容量恢复均通过。两处主机名推导发生在SMTP socket超时保护之外；修复不增加等待、不关闭TLS或证书身份检查，不修改远端SMTP域名解析。EHLO/Message-ID采用发件域，不自动使用机器canonical主机名；运营方仍需验证供应商策略。

receiver新记录Message-ID域和EHLO名称，实际收到的两封邮件必须使用example.test而非宿主主机名。新完整回归另行记录，不以定向成功覆盖原失败。捕获线程栈不含堆或locals，诊断只记录计数/状态/异常类，不写验证码、收件人或认证材料。源码依据为项目已留存的jakarta.mail2.0.5源JAR，以及[Jakarta Mail地址属性](https://jakartaee.github.io/mail-api/docs/api/jakarta.mail/jakarta/mail/internet/InternetAddress.html)、[Angus SMTP属性](https://eclipse-ee4j.github.io/angus-mail/docs/api/org.eclipse.angus.mail/org/eclipse/angus/mail/smtp/package-summary.html)。

## 最终结果

完整server最终17类51项0失败/错误/跳过（新增8、旧43），2分46秒；真实SMTP容量held61ms，Message-ID与EHLO域均实际断言。新ZIP SHA256为ff0efabe7090691b7ae019aee6b6774218931cad85a4d2172071c35e5b0d2eb5，51个分发文件与安装目录逐字节匹配；26组件/14许可正文/邮件源归档校验通过。发件域仅经过语法规范化，并非域所有权或供应商策略认证。旧全量拒绝、各定向拒绝、Message-ID/EHLO两个DNS栈与修复前后版本均保留。最终只读复核不等于重跑构建或公开部署。
