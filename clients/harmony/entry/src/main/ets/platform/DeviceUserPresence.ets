import { userAuth } from '@kit.UserAuthenticationKit';
import { UserPresence } from './Ports';
import { secureRandomBytes } from './SecureRandom';

/**
 * System PIN / face / fingerprint prompt at trust level ATL3. Anything other than an explicit success
 * (cancel, lockout, no credential enrolled, API error) is a failure: cached secrets stay sealed.
 */
export class DeviceUserPresence implements UserPresence {
  verify(title: string): Promise<boolean> {
    return new Promise<boolean>((resolve: (value: boolean) => void) => {
      try {
        const authParam: userAuth.AuthParam = {
          challenge: secureRandomBytes(32),
          authType: [userAuth.UserAuthType.PIN, userAuth.UserAuthType.FACE, userAuth.UserAuthType.FINGERPRINT],
          authTrustLevel: userAuth.AuthTrustLevel.ATL3,
        };
        const widgetParam: userAuth.WidgetParam = { title: title };
        const instance = userAuth.getUserAuthInstance(authParam, widgetParam);
        instance.on('result', {
          onResult: (result: userAuth.UserAuthResult): void => {
            try {
              instance.off('result');
            } catch (error) {
              // already detached
            }
            resolve(result.result === userAuth.UserAuthResultCode.SUCCESS);
          },
        });
        instance.start();
      } catch (error) {
        resolve(false);
      }
    });
  }
}
