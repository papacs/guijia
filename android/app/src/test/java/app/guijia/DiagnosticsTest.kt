package app.guijia

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import javax.net.ssl.SSLException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticsTest {
    @get:Rule val temp=TemporaryFolder()
    private val now=12345L*DAY_MS+10_000L

    @Test fun recordsAreBoundedAndRecoverAfterStop() {
        val dir=temp.newFolder()
        val j=RunJournal(dir)
        val first=RunRow(now,Trigger.AUTO,Outcome.START)
        j.record(first.copy(at=now-63*DAY_MS))
        j.record(first.copy(at=now-62*DAY_MS+1))
        j.record(first)
        j.record(first.copy(result=Outcome.OK,checked=4,moved=2,freed=120))
        j.record(first.copy(at=now+1))
        j.record(first.copy(at=now+2,kind=Trigger.MANUAL,result=Outcome.TIMEOUT))
        dir.listFiles()!!.first().appendText("incomplete\n")
        val rows=RunJournal(dir).read(now+2)
        assertEquals(3,rows.size)
        assertEquals(Outcome.TIMEOUT,rows[0].result)
        assertEquals(Outcome.START,rows[1].result)
        assertEquals(120L,rows[2].freed)
        val other=File(dir,"keep.me").apply{writeText("safe")}
        j.clear()
        assertEquals(0,j.read(now).size)
        assertTrue(other.exists())
    }

    @Test fun smallJournalAndNoUntrustedText() {
        val dir=temp.newFolder()
        val j=RunJournal(dir)
        val e=IOException("private/path/pic.jpg")
        for(i in 1..900) j.record(RunRow(now+i,Trigger.AUTO,failure(e,Stage.CONNECT)))
        val file=dir.listFiles()!!.single()
        assertTrue(file.length()<=32768)
        assertFalse(file.readText().contains("private"))
        assertEquals(now+900,j.read(now+901).first().at)
    }

    @Test fun onlyConsecutiveIdleChecksMerge() {
        val idle=RunRow(now,Trigger.AUTO,Outcome.OFFLINE)
        val transfer=idle.copy(result=Outcome.OK,checked=1)
        val groups=groupRuns(listOf(idle,idle,transfer,transfer,idle,idle.copy(kind=Trigger.TEST)))
        assertEquals(5,groups.size)
        assertEquals(2,groups.first().times)
    }

    @Test fun distinguishNetworkAndLocalFailure() {
        assertEquals(Outcome.WIFI,failure(Notice("x",Outcome.WIFI),Stage.CONNECT))
        assertEquals(Outcome.TIMEOUT,failure(SocketTimeoutException(),Stage.CONNECT))
        assertEquals(Outcome.TRUST,failure(SSLException("x"),Stage.CONNECT))
        assertEquals(Outcome.OFFLINE,failure(IOException(),Stage.CONNECT))
        assertEquals(Outcome.DROPPED,failure(IOException(),Stage.SEND))
        assertEquals(Outcome.READ,failure(IOException(),Stage.READ))
        assertEquals(Outcome.PAUSED,receiverFailure(503))
        assertEquals(Outcome.DISK,receiverFailure(507))
        assertEquals(Outcome.DENIED,receiverFailure(401))
    }

    @Test fun requireMatchingPackageSignerAndNewerVersion() {
        val data="test app".toByteArray()
        val hash=MessageDigest.getInstance("SHA-256").digest(data).hex()
        val info=UpdateInfo(4,"0.2.4-preview",data.size.toLong(),hash)
        fun allowed(name:String="demo",code:Long=4,ids:Set<String> = setOf("key"),old:Long=3)=
            validUpgrade(info,"demo",old,name,code,info.version,setOf("key"),ids)
        assertTrue(allowed())
        assertFalse(allowed(name="other"))
        assertFalse(allowed(ids=setOf("bad")))
        assertFalse(allowed(ids=emptySet()))
        assertFalse(allowed(old=4))
        assertFalse(allowed(code=5))
        val out=ByteArrayOutputStream()
        verifiedCopy(info,data.inputStream(),out)
        assertArrayEquals(data,out.toByteArray())
        for(bad in listOf("test","test app!","test apk"))
            assertTrue(runCatching { verifiedCopy(info,bad.byteInputStream(),ByteArrayOutputStream()) }.isFailure)
        assertTrue(runCatching { info.copy(version="../0.2.4-preview").validate() }.isFailure)
        assertTrue(runCatching { info.copy(size=Long.MAX_VALUE).validate() }.isFailure)
    }
}
