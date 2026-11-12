package com.xallor.app.clipboard

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ClipboardLifetimeTest {
    private val owner="11111111-1111-4111-8111-111111111111"
    private val label="xallor-22222222-2222-4222-8222-222222222222"
    private val clip=ClipboardLifetime.Metadata(owner,1,"boot-8",1000,31000)
    @Test fun boundaryAndRemainingTimeDoNotResetOnReturn() {
        assertEquals(ClipboardLifetime.Action.Recheck(1),ClipboardLifetime.evaluate(owner,label,clip,"boot-8",30999))
        assertEquals(ClipboardLifetime.Action.Clear,ClipboardLifetime.evaluate(owner,label,clip,"boot-8",31000))
        assertEquals(ClipboardLifetime.Action.Clear,ClipboardLifetime.evaluate(owner,label,clip,"boot-8",40000))
    }
    @Test fun normalForeignReplacementAndMissingAttributionAreUntouched() {
        for((expected,tag,meta) in listOf(Triple(null,label,clip),Triple(owner,"foreign",clip),Triple(owner,label,null),
            Triple(owner,label,clip.copy(owner="33333333-3333-4333-8333-333333333333")))) {
            assertEquals(ClipboardLifetime.Action.Leave,ClipboardLifetime.evaluate(expected,tag,meta,"boot-8",40000))
        }
    }
    @Test fun differentClockEpochOrRollbackCannotExtendOwnedLifetime() {
        assertEquals(ClipboardLifetime.Action.Clear,ClipboardLifetime.evaluate(owner,label,clip,"boot-9",2000))
        assertEquals(ClipboardLifetime.Action.Clear,ClipboardLifetime.evaluate(owner,label,clip,"uncertain-process-new",2000))
        assertEquals(ClipboardLifetime.Action.Clear,ClipboardLifetime.evaluate(owner,label,clip,"boot-8",999))
    }
    @Test fun malformedOwnedDeadlineOrVersionFailsClosedWithoutOverflow() {
        for(value in listOf(clip.copy(version=2),clip.copy(created=-1),clip.copy(expires=31001),clip.copy(created=Long.MAX_VALUE,expires=Long.MIN_VALUE))) {
            assertEquals(ClipboardLifetime.Action.Clear,ClipboardLifetime.evaluate(owner,label,value,"boot-8",2000))
        }
    }
    @Test fun oldTimerObservingNewCopyKeepsTheNewOriginalDeadline() {
        val newer=clip.copy(created=20000,expires=50000)
        assertEquals(ClipboardLifetime.Action.Recheck(19000),ClipboardLifetime.evaluate(owner,label,newer,"boot-8",31000))
    }
    @Test fun prefixOnlyOrNoncanonicalIdentifiersDoNotEstablishOwnership() {
        for(tag in listOf("xallor-anything","xallor-1-1-1-1-1","foreign-$label"))
            assertEquals(ClipboardLifetime.Action.Leave,ClipboardLifetime.evaluate(owner,tag,clip,"boot-8",40000))
    }
    @Test fun failedCommitWithUpdatedMemoryStillRequiresAnotherConfirmedDiskWrite() {
        var memory:String?=null;var disk:String?=null;var allow=false
        val proofs=mutableListOf<String>();var number=0
        val random={java.util.UUID(0,(++number).toLong()).toString()}
        val save={id:String,proof:String ->memory=id;proofs+=proof;if(allow) {disk=id;true} else false}
        assertThrows(IllegalStateException::class.java) {ClipboardLifetime.establish({memory},save,random)}
        assertNotNull(memory);assertNull(disk)
        assertThrows(IllegalStateException::class.java) {ClipboardLifetime.establish({memory},save,random)}
        assertNull(disk);allow=true
        val id=ClipboardLifetime.establish({memory},save,random)
        assertEquals(id,disk);assertEquals(3,proofs.size);assertEquals(3,proofs.toSet().size)
    }
    @Test fun existingOwnerStillWritesNewConfirmationGenerationOnEachPublish() {
        val proofs=mutableListOf<String>();var number=0
        repeat(2) {assertEquals(owner,ClipboardLifetime.establish({owner},{_,proof ->proofs+=proof;true},{java.util.UUID(0,(++number).toLong()).toString()}))}
        assertEquals(2,proofs.toSet().size)
    }
}
