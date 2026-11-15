"""Cooperative, bounded reads; a reader owns its socket and closes it itself."""
import io,select,time

class CancellationReader(io.RawIOBase):
    def __init__(self,connection,cancelled):
        super().__init__();self.connection=connection;self.cancelled=cancelled
    def readable(self):return True
    def close(self):
        try:
            if not self.closed:self.connection.close()
        finally:super().close()
    def readinto(self,buffer):
        deadline=time.monotonic()+5
        while True:
            if self.cancelled():raise OSError('Fixture request cancelled')
            remaining=deadline-time.monotonic()
            if remaining<=0:raise TimeoutError('Fixture read timed out')
            ready,_,_=select.select([self.connection],[],[],min(.1,remaining))
            if ready:return self.connection.recv_into(buffer)
