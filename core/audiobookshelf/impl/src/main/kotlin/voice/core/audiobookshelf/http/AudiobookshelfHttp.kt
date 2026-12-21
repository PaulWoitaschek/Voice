package voice.core.audiobookshelf.http

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.create
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.api.AudiobookshelfApi
import voice.core.audiobookshelf.audiobookshelfJson
import voice.core.logging.api.Logger

@SingleIn(AppScope::class)
@Inject
internal class AudiobookshelfHttp(
  private val accountStore: AccountStore,
  okHttpClient: OkHttpClient,
) {

  val client: OkHttpClient =
    okHttpClient
      .newBuilder()
      .connectTimeout(10, TimeUnit.SECONDS)
      .readTimeout(30, TimeUnit.SECONDS)
      .build()

  private val apis = ConcurrentHashMap<String, AudiobookshelfApi>()
  private var authenticated: LoginHttp? = null

  fun api(serverUrl: String): AudiobookshelfApi =
    apis.getOrPut(serverUrl) { retrofit(serverUrl, client) }

  fun authenticatedApi(account: Account): AudiobookshelfApi = forLogin(account).api

  fun authenticatedClient(account: Account): OkHttpClient = forLogin(account).client

  @Synchronized
  private fun forLogin(account: Account): LoginHttp {
    return authenticated?.takeIf { account.sameLogin(it.login) }
      ?: LoginHttp(account).also { authenticated = it }
  }

  fun withToken(
    serverUrl: String,
    token: String,
  ): AudiobookshelfApi {
    val tokenClient =
      client
        .newBuilder()
        .addInterceptor { chain -> chain.proceed(chain.request().withToken(token)) }
        .build()
    return retrofit(serverUrl, tokenClient)
  }

  private fun retrofit(
    serverUrl: String,
    client: OkHttpClient,
  ): AudiobookshelfApi {
    return Retrofit.Builder()
      .baseUrl(serverUrl)
      .client(client)
      .addConverterFactory(StreamingJsonConverterFactory(audiobookshelfJson))
      // platform: writes the requests
      .addConverterFactory(audiobookshelfJson.asConverterFactory("application/json".toMediaType()))
      .build()
      .create()
  }

  private inner class LoginHttp(val login: Account) : Interceptor, Authenticator {
    val client =
      this@AudiobookshelfHttp.client.newBuilder().addInterceptor(this).authenticator(this).build()
    val api = retrofit(login.serverUrl, client)

    private fun currentAccount(): Account? = runBlocking {
      accountStore.data.first()?.takeIf { login.sameLogin(it) && !it.needsLogin }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
      val request = chain.request()
      if (!request.url.toString().startsWith(login.serverUrl)) return chain.proceed(request)
      val account = currentAccount() ?: throw IOException("The login is no longer active")
      return chain.proceed(request.withToken(account.accessToken))
    }

    override fun authenticate(
      route: Route?,
      response: Response,
    ): Request? {
      val request = response.request
      synchronized(this) {
        val account = currentAccount() ?: return null
        if (!request.url.toString().startsWith(account.serverUrl)) return null
        if (response.priorResponse != null) return null

        val usedToken = request.header("Authorization")?.removePrefix("Bearer ")
        if (usedToken != account.accessToken) {
          // guard: another request refreshed the tokens in the meantime
          return request.withToken(account.accessToken)
        }

        val refreshed =
          try {
            this@AudiobookshelfHttp.api(account.serverUrl).refresh(account.refreshToken).execute()
          } catch (e: IOException) {
            Logger.w(e, "Could not refresh the access token")
            return null
          }
        val user = refreshed.body()?.user
        val accessToken = user?.accessToken
        val refreshToken = user?.refreshToken
        if (!refreshed.isSuccessful || accessToken == null || refreshToken == null) {
          if (refreshed.code() == 401 || refreshed.code() == 403) {
            Logger.w("The server declined the refresh token, signing in again is needed")
            val _ = updateLogin(account) { it.copy(needsLogin = true) }
          }
          return null
        }
        if (user.id != account.userId) return null
        val updated =
          updateLogin(account) { it.copy(accessToken = accessToken, refreshToken = refreshToken) }
            ?: return null
        return request.withToken(updated.accessToken)
      }
    }

    private fun updateLogin(previous: Account, change: (Account) -> Account): Account? =
      runBlocking {
        accountStore
          .updateData { current ->
            if (
              current != null &&
                login.sameLogin(current) &&
                current.refreshToken == previous.refreshToken
            )
              change(current)
            else current
          }
          ?.takeIf { login.sameLogin(it) && !it.needsLogin }
      }
  }
}

private fun Request.withToken(token: String): Request {
  return newBuilder().header("Authorization", "Bearer $token").build()
}
