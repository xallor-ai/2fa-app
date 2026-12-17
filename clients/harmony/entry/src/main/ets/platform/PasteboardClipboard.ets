import { pasteboard } from '@kit.BasicServicesKit';
import { SensitiveClipboard } from './Ports';

/**
 * Copies a one-time code to the system pasteboard for the local device only (no distributed paste) and
 * clears it after `lifetimeMillis`, but only if nobody copied anything since: the pasteboard change
 * counter (needs no read permission) must still equal the value recorded right after our write.
 */
export class PasteboardClipboard implements SensitiveClipboard {
  private timer: number = -1;

  copy(text: string, lifetimeMillis: number): void {
    const board = pasteboard.getSystemPasteboard();
    const data = pasteboard.createData(pasteboard.MIMETYPE_TEXT_PLAIN, text);
    const property = data.getProperty();
    property.shareOption = pasteboard.ShareOption.LOCALDEVICE;
    property.localOnly = true;
    data.setProperty(property);
    board.setDataSync(data);
    const version = board.getChangeCount();
    this.cancel();
    this.timer = setTimeout(() => {
      this.timer = -1;
      try {
        if (board.getChangeCount() === version) {
          board.clearDataSync();
        }
      } catch (error) {
        // Best effort: nothing safe to do if the pasteboard service is unavailable.
      }
    }, lifetimeMillis);
  }

  private cancel(): void {
    if (this.timer >= 0) {
      clearTimeout(this.timer);
      this.timer = -1;
    }
  }
}
