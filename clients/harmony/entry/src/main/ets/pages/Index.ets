import { AppController, CodeRow, describeFailure } from '../app/AppController';
import { SelfTestLine, runSelfTest } from '../app/SelfTest';
import { FileVaultStorage } from '../platform/FileVaultStorage';
import { HuksKeyProtection } from '../platform/HuksKeyProtection';
import { DeviceUserPresence } from '../platform/DeviceUserPresence';
import { PasteboardClipboard } from '../platform/PasteboardClipboard';
import { SystemClock } from '../platform/SystemClock';
import { KeyProtection, VaultStorage } from '../platform/Ports';

function format(code: string): string {
  const half = code.length / 2;
  return `${code.substring(0, half)} ${code.substring(half)}`;
}

@Entry
@Component
struct Index {
  @StorageLink('lockTick') @Watch('onLockTick') lockTick: number = 0;
  @State screen: string = 'login';
  @State busy: boolean = false;
  @State status: string = '';
  @State origin: string = '';
  @State email: string = '';
  @State password: string = '';
  @State rows: CodeRow[] = [];
  @State selfTest: SelfTestLine[] = [];
  private controller: AppController | null = null;
  private storage: VaultStorage | null = null;
  private keys: KeyProtection | null = null;
  private timer: number = -1;

  aboutToAppear(): void {
    const directory = AppStorage.get<string>('filesDir') ?? '';
    const storage = new FileVaultStorage(directory);
    const keys = new HuksKeyProtection();
    const controller = new AppController(storage, keys, new DeviceUserPresence(), new PasteboardClipboard(), new SystemClock());
    this.storage = storage;
    this.keys = keys;
    this.controller = controller;
    this.origin = controller.savedOrigin();
    this.screen = controller.hasCache() ? 'locked' : 'login';
    this.timer = setInterval(() => {
      this.refresh();
    }, 1000);
  }

  aboutToDisappear(): void {
    if (this.timer >= 0) {
      clearInterval(this.timer);
    }
    this.controller?.lock();
  }

  onLockTick(): void {
    this.lockNow();
  }

  private refresh(): void {
    const controller = this.controller;
    if (controller !== null && controller.isUnlocked()) {
      this.rows = controller.rows();
    }
  }

  private lockNow(): void {
    const controller = this.controller;
    if (controller === null) {
      return;
    }
    controller.lock();
    this.rows = [];
    this.password = '';
    if (this.screen === 'list') {
      this.screen = controller.hasCache() ? 'locked' : 'login';
    }
  }

  private async signIn(): Promise<void> {
    const controller = this.controller;
    if (controller === null || this.busy) {
      return;
    }
    this.busy = true;
    this.status = '正在登录并派生密钥(Argon2id,可能需要几秒)…';
    try {
      const outcome = await controller.signIn(this.origin, this.email, this.password);
      this.password = '';
      this.rows = controller.rows();
      this.screen = 'list';
      this.status = outcome.notice;
    } catch (error) {
      this.status = describeFailure(error as Error);
    } finally {
      this.password = '';
      this.busy = false;
    }
  }

  private async unlock(): Promise<void> {
    const controller = this.controller;
    if (controller === null || this.busy) {
      return;
    }
    this.busy = true;
    try {
      if (await controller.unlockCache()) {
        this.rows = controller.rows();
        this.screen = 'list';
        this.status = '';
      } else {
        this.status = '未通过身份验证';
      }
    } catch (error) {
      this.status = '本地缓存无法读取,请重新登录';
    } finally {
      this.busy = false;
    }
  }

  private async forget(): Promise<void> {
    const controller = this.controller;
    if (controller === null) {
      return;
    }
    try {
      await controller.forget();
    } catch (error) {
      // The cache file is removed first; a keystore failure leaves only an unusable key behind.
    }
    this.rows = [];
    this.screen = 'login';
    this.status = '已清除本地数据';
  }

  private async runChecks(): Promise<void> {
    if (this.storage === null || this.keys === null || this.busy) {
      return;
    }
    this.busy = true;
    this.status = '自检运行中…';
    try {
      this.selfTest = await runSelfTest(this.storage, this.keys);
      this.status = '';
    } finally {
      this.busy = false;
    }
  }

  build() {
    Column({ space: 12 }) {
      Text('Xallor 验证器')
        .fontSize(24)
        .fontWeight(FontWeight.Bold)
      Text('HarmonyOS 适配验证版 · 只读云端保险库')
        .fontSize(12)
        .fontColor('#99000000')

      if (this.screen === 'login') {
        this.LoginForm()
      } else if (this.screen === 'locked') {
        this.LockedView()
      } else {
        this.CodeList()
      }

      if (this.status.length > 0) {
        Text(this.status)
          .fontSize(14)
          .fontColor('#C62828')
      }
      if (this.busy) {
        LoadingProgress().width(32).height(32)
      }
      if (this.selfTest.length > 0) {
        this.SelfTestView()
      }
      Blank()
      Button('运行设备自检', { type: ButtonType.Normal })
        .height(36)
        .fontSize(13)
        .backgroundColor('#F0F0F0')
        .fontColor('#E6000000')
        .enabled(!this.busy)
        .onClick(() => {
          this.runChecks();
        })
    }
    .width('100%')
    .height('100%')
    .padding(16)
  }

  @Builder
  LoginForm() {
    Column({ space: 10 }) {
      TextInput({ placeholder: '服务地址 https://…', text: this.origin })
        .type(InputType.URL)
        .onChange((value: string) => {
          this.origin = value;
        })
      TextInput({ placeholder: '邮箱', text: this.email })
        .type(InputType.Email)
        .onChange((value: string) => {
          this.email = value;
        })
      TextInput({ placeholder: '密码', text: this.password })
        .type(InputType.Password)
        .copyOption(CopyOptions.None)
        .onChange((value: string) => {
          this.password = value;
        })
      Button('登录并读取云端保险库')
        .width('100%')
        .enabled(!this.busy && this.origin.length > 0 && this.email.length > 0 && this.password.length > 0)
        .onClick(() => {
          this.signIn();
        })
    }
  }

  @Builder
  LockedView() {
    Column({ space: 10 }) {
      Text('已锁定').fontSize(18)
      Button('验证身份并解锁')
        .width('100%')
        .enabled(!this.busy)
        .onClick(() => {
          this.unlock();
        })
      Button('清除本地数据并重新登录', { type: ButtonType.Normal })
        .width('100%')
        .backgroundColor('#F0F0F0')
        .fontColor('#C62828')
        .onClick(() => {
          this.forget();
        })
    }
  }

  @Builder
  CodeList() {
    Column({ space: 8 }) {
      Row({ space: 8 }) {
        Button('锁定', { type: ButtonType.Normal })
          .height(32)
          .onClick(() => {
            this.lockNow();
          })
        Button('清除本地数据', { type: ButtonType.Normal })
          .height(32)
          .backgroundColor('#F0F0F0')
          .fontColor('#C62828')
          .onClick(() => {
            this.forget();
          })
      }
      if (this.rows.length === 0) {
        Text('保险库中没有令牌').fontSize(14)
      }
      List({ space: 8 }) {
        ForEach(this.rows, (row: CodeRow) => {
          ListItem() {
            Row() {
              Column({ space: 2 }) {
                Text(row.issuer.length > 0 ? row.issuer : row.account)
                  .fontSize(16)
                  .fontWeight(FontWeight.Medium)
                Text(row.issuer.length > 0 ? row.account : '')
                  .fontSize(12)
                  .fontColor('#99000000')
                if (row.group.length > 0) {
                  Text(row.group).fontSize(11).fontColor('#66000000')
                }
              }
              .alignItems(HorizontalAlign.Start)
              .layoutWeight(1)
              Column({ space: 4 }) {
                Text(format(row.code))
                  .fontSize(24)
                  .fontWeight(FontWeight.Bold)
                  .fontFamily('monospace')
                Progress({ value: row.remaining, total: row.period, type: ProgressType.Linear })
                  .width(96)
                Text(`${row.remaining}s`).fontSize(11).fontColor('#99000000')
              }
              .alignItems(HorizontalAlign.End)
            }
            .width('100%')
            .padding(12)
            .borderRadius(12)
            .backgroundColor('#F7F7F7')
            .onClick(() => {
              this.controller?.copy(row.code);
              this.getUIContext().getPromptAction().showToast({ message: '已复制,30 秒后清除' });
            })
          }
        }, (row: CodeRow) => `${row.id}:${row.code}`)
      }
      .layoutWeight(1)
    }
    .layoutWeight(1)
  }

  @Builder
  SelfTestView() {
    Column({ space: 4 }) {
      Text('设备自检').fontSize(14).fontWeight(FontWeight.Medium)
      ForEach(this.selfTest, (line: SelfTestLine) => {
        Text(`${line.ok ? '✔' : '✖'} ${line.name}: ${line.detail}`)
          .fontSize(12)
          .fontColor(line.ok ? '#2E7D32' : '#C62828')
      }, (line: SelfTestLine) => line.name)
    }
    .alignItems(HorizontalAlign.Start)
    .width('100%')
  }
}
