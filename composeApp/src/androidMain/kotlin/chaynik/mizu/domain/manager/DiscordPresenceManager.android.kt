package chaynik.mizu.domain.manager

import android.content.Context
import android.os.Handler
import android.os.Looper

public class AndroidDiscordPresenceManager private constructor(
	controller: DiscordPresenceManager
) : DiscordPresenceManager by controller {
	public constructor(context: Context, sdk: AndroidDiscordSdk? = null) : this(controller(context, sdk))

	private companion object {
		fun controller(context: Context, sdk: AndroidDiscordSdk?): DiscordPresenceManager {
			val main = Handler(Looper.getMainLooper())
			val app = context.applicationContext
			return DiscordPresenceController(
				nowMs = System::currentTimeMillis,
				dispatch = { command ->
					if (Looper.myLooper() == main.looper) command() else main.post { command() }
				},
				applicationId = sdk?.applicationId.orEmpty(),
				openTransport = sdk?.let { transportSdk ->
					{
						try {
							transportSdk.openTransport(app)
						} catch (_: LinkageError) {
							null
						}
					}
				}
			)
		}
	}
}

public interface AndroidDiscordSdk {
	public val applicationId: String
	public fun openTransport(context: Context): DiscordPresenceTransport?
}
