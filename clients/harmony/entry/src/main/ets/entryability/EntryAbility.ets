import { AbilityConstant, UIAbility, Want } from '@kit.AbilityKit';
import { hilog } from '@kit.PerformanceAnalysisKit';
import { window } from '@kit.ArkUI';

export default class EntryAbility extends UIAbility {
  onCreate(want: Want, launchParam: AbilityConstant.LaunchParam): void {
    AppStorage.setOrCreate<string>('filesDir', this.context.filesDir);
    AppStorage.setOrCreate<number>('lockTick', 0);
  }

  onWindowStageCreate(windowStage: window.WindowStage): void {
    windowStage.loadContent('pages/Index', (err) => {
      if (err.code) {
        hilog.error(0x0000, 'xallor', 'Failed to load content: %{public}d', err.code);
      }
    });
  }

  /** Policy: secrets leave memory whenever the app leaves the foreground; the page re-locks itself. */
  onBackground(): void {
    AppStorage.setOrCreate<number>('lockTick', Date.now());
  }
}
